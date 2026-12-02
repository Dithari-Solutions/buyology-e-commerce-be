package com.buyology.ecommerce.distributor.returns;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNote;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorPolicyProperties;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.order.service.DistributorStockLock;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.payment.service.DistributorFileService;
import com.buyology.ecommerce.distributor.payment.service.ProofFileInspector;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Returns (RMA) on delivered order lines: the distributor opens one (units, reason, serials, proof photos);
 * Dithari's returns desk approves or rejects it, marks the goods received, and settles it, with a credit note
 * (applied to open invoices or kept as account credit) or a replacement.
 */
@Service
public class DistributorReturnService {

    public static final String PREFIX = "RMA";
    public static final int MAX_PHOTOS = 5;
    static final String RETURNS_DESK = "Dithari returns desk";
    private static final Pattern SERIAL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,63}");
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record PhotoRef(UUID id) {}

    public record NewReturnInput(String orderId, String lineKey, Integer quantity, List<String> serials, String reason,
                                 String description, String resolution, List<PhotoRef> photos) {}

    public record NoteInput(String note) {}

    public record RejectInput(String reason) {}

    public record SettleInput(String outcome, BigDecimal amount, String apply, String note) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventView(String status, Instant at, String outcome, String note) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RmaView(String id, UUID uuid, Instant createdAt, String createdBy, String orderId, String lineKey,
                          String productName, String sku, List<String> serials, int quantity, String reason,
                          String description, List<StoredFileView> photos, String resolution, String status, String outcome,
                          List<EventView> history, String creditNoteId, BigDecimal creditAmount, String rejectionReason,
                          BigDecimal unitPrice) {}

    public record CompanyRef(UUID id, String name, String countryCode) {}

    public record AdminRmaView(@JsonUnwrapped RmaView rma, CompanyRef company) {}

    private final DistributorReturnRepository returns;
    private final DistributorReturnEventRepository events;
    private final DistributorReturnPhotoRepository photos;
    private final DistributorOrderService orderService;
    private final DistributorOrderRepository orders;
    private final DistributorOrderLineRepository orderLines;
    private final DistributorInvoiceRepository invoices;
    private final DistributorCreditNoteService creditNotes;
    private final DistributorAllocationService allocations;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final ContaboObjectService storage;
    private final DistributorStockLock lock;
    private final DocumentNumbers numbers;
    private final DistributorPolicyProperties policy;
    private final DistributorNotifier notifier;
    private final DistributorCommerceMailer mailer;
    private final DistributorAudit audit;
    private final ObjectMapper objectMapper;

    public DistributorReturnService(DistributorReturnRepository returns, DistributorReturnEventRepository events,
                                    DistributorReturnPhotoRepository photos, DistributorOrderService orderService,
                                    DistributorOrderRepository orders, DistributorOrderLineRepository orderLines,
                                    DistributorInvoiceRepository invoices, DistributorCreditNoteService creditNotes,
                                    DistributorAllocationService allocations, DistributorCompanyRepository companies,
                                    CountryRepository countries, ContaboObjectService storage, DistributorStockLock lock,
                                    DocumentNumbers numbers, DistributorPolicyProperties policy, DistributorNotifier notifier,
                                    DistributorCommerceMailer mailer, DistributorAudit audit, ObjectMapper objectMapper) {
        this.returns = returns;
        this.events = events;
        this.photos = photos;
        this.orderService = orderService;
        this.orders = orders;
        this.orderLines = orderLines;
        this.invoices = invoices;
        this.creditNotes = creditNotes;
        this.allocations = allocations;
        this.companies = companies;
        this.countries = countries;
        this.storage = storage;
        this.lock = lock;
        this.numbers = numbers;
        this.policy = policy;
        this.notifier = notifier;
        this.mailer = mailer;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    // ── photos ──────────────────────────────────────────────────────────────────

    /** A proof photo, judged by its bytes (PDF, PNG or JPEG, at most 10 MB) and stored privately. */
    @Transactional
    public StoredFileView uploadPhoto(DistributorPrincipal principal, MultipartFile upload) {
        if (upload == null || upload.isEmpty()) throw DistributorException.badRequest("document_type", "Choose a file");
        if (upload.getSize() > ProofFileInspector.MAX_BYTES) {
            throw DistributorException.badRequest("document_size", "Each photo must be 10 MB or smaller");
        }
        byte[] bytes;
        try {
            bytes = upload.getBytes();
        } catch (IOException e) {
            throw DistributorException.badRequest("document_type", "The file could not be read");
        }
        ProofFileInspector.Kind kind = ProofFileInspector.inspect(bytes);
        String key = DistributorFileService.PREFIX + principal.companyId() + "/returns/" + UUID.randomUUID() + "." + kind.extension();
        storage.uploadBytes(key, bytes, kind.contentType());
        DistributorReturnPhoto photo = new DistributorReturnPhoto();
        photo.setCompanyId(principal.companyId());
        photo.setObjectKey(key);
        photo.setFileName(ProofFileInspector.displayName(upload.getOriginalFilename(), kind));
        photo.setContentType(kind.contentType());
        photo.setSizeBytes(bytes.length);
        photo.setUploadedByMemberId(principal.memberId());
        photo.setCreatedAt(Instant.now());
        DistributorReturnPhoto saved = photos.save(photo);
        audit.success("DISTRIBUTOR_RETURN_PHOTO_UPLOAD", "DistributorReturnPhoto", saved.getId(), "to", kind.contentType());
        return view(saved);
    }

    @Transactional(readOnly = true)
    public SignedUrlView photoUrl(UUID companyId, String rmaIdOrNumber, UUID fileId) {
        DistributorReturn rma = find(companyId, rmaIdOrNumber);
        return sign(photos.findByIdAndReturnId(fileId, rma.getId()).orElseThrow(DistributorException::notFound));
    }

    @Transactional(readOnly = true)
    public SignedUrlView adminPhotoUrl(String rmaIdOrNumber, UUID fileId) {
        DistributorReturn rma = findAny(rmaIdOrNumber);
        return sign(photos.findByIdAndReturnId(fileId, rma.getId()).orElseThrow(DistributorException::notFound));
    }

    private SignedUrlView sign(DistributorReturnPhoto photo) {
        if (!ContaboObjectService.isKeyUnder(photo.getObjectKey(), DistributorFileService.PREFIX + photo.getCompanyId() + "/")) {
            // A key outside the company's folder is never signed, whatever the row says.
            throw DistributorException.notFound();
        }
        Duration ttl = DistributorFileService.LINK_TTL;
        return new SignedUrlView(storage.getShortLivedPrivateUrl(photo.getObjectKey(), ttl), Instant.now().plus(ttl));
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<RmaView> list(UUID companyId, String status) {
        String filter = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        return views(returns.findByCompanyIdOrderByCreatedAtDesc(companyId).stream()
                .filter(r -> filter == null || r.getStatus().api().equals(filter)).toList());
    }

    @Transactional(readOnly = true)
    public RmaView get(UUID companyId, String idOrNumber) {
        return views(List.of(find(companyId, idOrNumber))).get(0);
    }

    @Transactional
    public RmaView create(DistributorPrincipal principal, NewReturnInput input) {
        if (input == null || input.orderId() == null || input.orderId().isBlank()) {
            throw DistributorException.invalid("orderId", "Choose the order");
        }
        DistributorOrder order = orderService.find(principal.companyId(), input.orderId().trim());
        if (order.getStatus() != DistributorOrderStatus.DELIVERED || order.getDeliveredAt() == null) {
            throw DistributorException.conflict("return_not_delivered", "Only a delivered order's units can be returned");
        }
        String lineKey = input.lineKey() == null ? "" : input.lineKey().trim();
        List<DistributorOrderLine> lines = orderLines.findByOrderIdInOrderByPositionAsc(List.of(order.getId()));
        Map<UUID, String> allocationNumbers = allocations.numbers(lines.stream().map(DistributorOrderLine::getAllocationId)
                .filter(Objects::nonNull).toList());
        DistributorOrderLine line = lines.stream().filter(l -> lineKey.equals(key(l, allocationNumbers))).findFirst()
                .orElseThrow(() -> DistributorException.notFound("not_found", "That order line was not found"));
        DistributorReturn.Reason reason = DistributorReturn.Reason.fromApi(input.reason());
        if (reason == null) throw DistributorException.invalid("reason", "Choose the reason");
        DistributorReturn.Resolution resolution = DistributorReturn.Resolution.fromApi(input.resolution());
        if (resolution == null) throw DistributorException.invalid("resolution", "Choose what you would like");
        int quantity = input.quantity() == null ? 0 : input.quantity();
        if (quantity < 1) throw DistributorException.badRequest("return_no_units", "Return at least one unit");
        String description = input.description() == null ? "" : input.description().trim();
        if (description.isEmpty() || description.length() > 2000) {
            throw DistributorException.invalid("description", "Describe the problem (up to 2000 characters)");
        }
        List<String> serials = serials(input.serials(), quantity);
        Instant now = Instant.now();
        if (reason.arrival() && order.getDeliveredAt().plus(Duration.ofDays(policy.getReturnWindowDays())).isBefore(now)) {
            throw DistributorException.conflict("return_window_closed", "Arrival problems are reported within "
                    + policy.getReturnWindowDays() + " days of delivery");
        }
        if (!reason.arrival() && order.getDeliveredAt().plus(Duration.ofDays(policy.getDefectReturnDays())).isBefore(now)) {
            throw DistributorException.conflict("return_warranty_inactive", "Defects are returned within "
                    + policy.getDefectReturnDays() + " days of delivery");
        }
        List<UUID> photoIds = input.photos() == null ? List.of() : input.photos().stream().filter(Objects::nonNull)
                .map(PhotoRef::id).filter(Objects::nonNull).distinct().toList();
        if (photoIds.size() > MAX_PHOTOS) throw DistributorException.badRequest("return_photo_invalid", "Attach up to 5 photos");
        List<DistributorReturnPhoto> attached = photoIds.isEmpty() ? List.of()
                : photos.findByCompanyIdAndIdIn(principal.companyId(), photoIds);
        if (attached.size() != photoIds.size() || attached.stream().anyMatch(p -> p.getReturnId() != null)) {
            throw DistributorException.badRequest("return_photo_invalid", "Upload the photos again");
        }

        // One return at a time across the servers, so two cannot both claim the last units of a line.
        lock.acquire();
        List<DistributorReturn> earlier = returns.findByOrderId(order.getId()).stream()
                .filter(r -> r.getStatus() != DistributorReturn.Status.REJECTED).toList();
        int alreadyReturned = earlier.stream().filter(r -> r.getOrderLineId().equals(line.getId()))
                .mapToInt(DistributorReturn::getQuantity).sum();
        if (quantity > line.getQuantity() - alreadyReturned) {
            throw DistributorException.conflict("return_already_returned", "Only " + Math.max(0, line.getQuantity() - alreadyReturned)
                    + " unit(s) of this line can still be returned");
        }
        Set<String> taken = new HashSet<>();
        earlier.forEach(r -> taken.addAll(serialsOf(r)));
        if (serials.stream().anyMatch(taken::contains)) {
            throw DistributorException.conflict("return_already_returned", "A serial number is already in another return");
        }

        DistributorReturn rma = new DistributorReturn();
        rma.setNumber(numbers.next(PREFIX));
        rma.setCompanyId(principal.companyId());
        rma.setOrderId(order.getId());
        rma.setOrderLineId(line.getId());
        rma.setLineKey(lineKey);
        rma.setProductName(cut(line.getName(), 255));
        rma.setSku(cut(line.getSku(), 140));
        rma.setQuantity(quantity);
        rma.setUnitPrice(Money.of(line.getUnitPrice()));
        rma.setSerialsJson(json(serials));
        rma.setReason(reason);
        rma.setDescription(description);
        rma.setResolution(resolution);
        rma.setStatus(DistributorReturn.Status.REQUESTED);
        rma.setCreatedByMemberId(principal.memberId());
        rma.setCreatedByName(principal.name());
        DistributorReturn saved = returns.save(rma);
        events.save(new DistributorReturnEvent(saved.getId(), DistributorReturn.Status.REQUESTED, null, null, principal.userId(), now));
        attached.forEach(p -> p.setReturnId(saved.getId()));
        photos.saveAll(attached);
        audit.success("DISTRIBUTOR_RETURN_CREATE", "DistributorReturn", saved.getId(), "number", saved.getNumber(),
                "order", order.getNumber(), "count", quantity, "reason", reason.api());
        mailer.staffReturnOpened(companies.findById(order.getCompanyId()).map(DistributorCompany::getName).orElse("A distributor"),
                saved.getNumber(), order.getNumber(), quantity, reason.api());
        return views(List.of(saved)).get(0);
    }

    // ── Dithari's returns desk ───────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminRmaView> adminList(UUID companyId, String status) {
        String filter = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        return adminViews(returns.findForAdmin(companyId, PageRequest.of(0, 500)).stream()
                .filter(r -> filter == null || r.getStatus().api().equals(filter)).toList());
    }

    @Transactional(readOnly = true)
    public AdminRmaView adminGet(String idOrNumber) {
        return adminViews(List.of(findAny(idOrNumber))).get(0);
    }

    @Transactional
    public AdminRmaView approve(String idOrNumber, NoteInput input, UUID adminId) {
        DistributorReturn rma = findAny(idOrNumber);
        move(rma, DistributorReturn.Status.APPROVED, Set.of(DistributorReturn.Status.REQUESTED), null,
                note(input == null ? null : input.note()), adminId, "Send the units back as Dithari's returns desk instructs.");
        return adminViews(List.of(rma)).get(0);
    }

    @Transactional
    public AdminRmaView reject(String idOrNumber, RejectInput input, UUID adminId) {
        DistributorReturn rma = findAny(idOrNumber);
        String reason = input == null || input.reason() == null ? "" : input.reason().trim();
        if (reason.isEmpty()) throw DistributorException.badRequest("reason_required", "Give a reason");
        if (reason.length() > 500) throw DistributorException.badRequest("reason_too_long", "The reason is 500 characters at most");
        rma.setRejectionReason(reason);
        move(rma, DistributorReturn.Status.REJECTED, Set.of(DistributorReturn.Status.REQUESTED, DistributorReturn.Status.APPROVED),
                null, reason, adminId, "Reason: " + reason);
        return adminViews(List.of(rma)).get(0);
    }

    @Transactional
    public AdminRmaView receive(String idOrNumber, NoteInput input, UUID adminId) {
        DistributorReturn rma = findAny(idOrNumber);
        move(rma, DistributorReturn.Status.RECEIVED, Set.of(DistributorReturn.Status.APPROVED), null,
                note(input == null ? null : input.note()), adminId, "Dithari received the units.");
        return adminViews(List.of(rma)).get(0);
    }

    @Transactional
    public AdminRmaView settle(String idOrNumber, SettleInput input, UUID adminId) {
        DistributorReturn rma = findAny(idOrNumber);
        if (rma.getStatus() != DistributorReturn.Status.RECEIVED) {
            throw DistributorException.conflict("invalid_transition", "Only a received return can be settled")
                    .with("from", rma.getStatus().api()).with("to", "resolved");
        }
        String outcome = input == null || input.outcome() == null ? "credited" : input.outcome().trim().toLowerCase(Locale.ROOT);
        String noteText = note(input == null ? null : input.note());
        if ("replaced".equals(outcome)) {
            rma.setOutcome(DistributorReturn.Outcome.REPLACED);
            move(rma, DistributorReturn.Status.RESOLVED, Set.of(DistributorReturn.Status.RECEIVED), DistributorReturn.Outcome.REPLACED,
                    noteText, adminId, "Dithari is replacing the units.");
            return adminViews(List.of(rma)).get(0);
        }
        if (!"credited".equals(outcome)) throw DistributorException.invalid("outcome", "outcome must be credited or replaced");
        BigDecimal ceiling = Money.times(rma.getUnitPrice(), rma.getQuantity());
        BigDecimal amount = input == null || input.amount() == null ? ceiling : input.amount();
        if (!Money.positive(amount) || amount.compareTo(ceiling) > 0 || !Money.hasCents(amount)) {
            throw DistributorException.badRequest("invalid_amount", "The credit is above 0 and at most " + ceiling);
        }
        String apply = input == null || input.apply() == null ? "open_invoices" : input.apply().trim().toLowerCase(Locale.ROOT);
        if (!Set.of("open_invoices", "keep_as_credit").contains(apply)) {
            throw DistributorException.invalid("apply", "apply must be open_invoices or keep_as_credit");
        }
        DistributorOrder order = orders.findById(rma.getOrderId()).orElseThrow(DistributorException::notFound);
        DistributorCreditNote note = creditNotes.issue(new DistributorCreditNoteService.Issue(rma.getCompanyId(),
                DistributorCreditNote.Source.RETURN, rma.getNumber(), amount, order.getCurrency(),
                "Return " + rma.getNumber() + " of order " + order.getNumber(), order.getId(), rma.getId(), null, null, adminId,
                RETURNS_DESK));
        if ("open_invoices".equals(apply)) {
            Instant now = Instant.now();
            // The return's own order first, then the oldest debt.
            invoices.findByOrderId(order.getId()).ifPresent(own -> creditNotes.apply(note, List.of(own), now));
            List<DistributorInvoice> open = invoices.findByCompanyIdAndStatus(rma.getCompanyId(), DistributorInvoice.Status.OPEN);
            creditNotes.apply(note, open, now);
        }
        rma.setCreditNoteId(note.getId());
        rma.setOutcome(DistributorReturn.Outcome.CREDITED);
        move(rma, DistributorReturn.Status.RESOLVED, Set.of(DistributorReturn.Status.RECEIVED), DistributorReturn.Outcome.CREDITED,
                noteText, adminId, "Credit note " + note.getNumber() + " for " + order.getCurrency() + " "
                        + Money.of(amount).toPlainString() + ".");
        creditNotes.announce(note, "return " + rma.getNumber());
        return adminViews(List.of(rma)).get(0);
    }

    private void move(DistributorReturn rma, DistributorReturn.Status to, Set<DistributorReturn.Status> from,
                      DistributorReturn.Outcome outcome, String note, UUID adminId, String detail) {
        if (!from.contains(rma.getStatus())) {
            throw DistributorException.conflict("invalid_transition", "The return is " + rma.getStatus().api())
                    .with("from", rma.getStatus().api()).with("to", to.api());
        }
        String previous = rma.getStatus().api();
        rma.setStatus(to);
        returns.save(rma);
        events.save(new DistributorReturnEvent(rma.getId(), to, outcome, note, adminId, Instant.now()));
        audit.success("DISTRIBUTOR_RETURN_STATUS", "DistributorReturn", rma.getId(), "from", previous, "to", to.api());
        String shown = outcome == null ? to.api() : outcome.api();
        Set<String> recipients = notifier.fanOut(rma.getCompanyId(), DistributorNotifier.RMA_UPDATED,
                DistributorNotifier.params("rmaId", rma.getNumber(), "status", shown), "/returns/" + rma.getNumber(),
                notifier.team(rma.getCompanyId(), rma.getCreatedByMemberId(), DistributorMember.Role.OWNER,
                        DistributorMember.Role.LOGISTICS));
        mailer.returnUpdated(recipients, rma.getNumber(), shown, detail);
    }

    // ── helpers and views ────────────────────────────────────────────────────────

    /** A line's key as the dashboard shows it: {@code allocation:AL-…} for an allocation line. */
    static String key(DistributorOrderLine line, Map<UUID, String> allocationNumbers) {
        String allocation = line.getAllocationId() == null ? null : allocationNumbers.get(line.getAllocationId());
        return allocation != null ? "allocation:" + allocation : line.key();
    }

    static List<String> serials(List<String> raw, int quantity) {
        if (raw == null) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (String value : raw) {
            if (value == null || value.isBlank()) continue;
            String serial = value.trim();
            if (!SERIAL.matcher(serial).matches()) throw DistributorException.invalid("serials", "A serial number is not valid");
            if (!out.add(serial)) throw DistributorException.invalid("serials", "A serial number appears twice");
        }
        if (out.size() > quantity) throw DistributorException.invalid("serials", "More serial numbers than units");
        return new ArrayList<>(out);
    }

    private List<String> serialsOf(DistributorReturn rma) {
        try {
            return objectMapper.readValue(rma.getSerialsJson(), STRINGS);
        } catch (Exception e) {
            return List.of();
        }
    }

    private String json(List<String> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            return "[]";
        }
    }

    private static String note(String value) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > 500) throw DistributorException.invalid("note", "The note is 500 characters at most");
        return trimmed;
    }

    private DistributorReturn find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? returns.findByIdAndCompanyId(uuid, companyId) : returns.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    private DistributorReturn findAny(String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? returns.findById(uuid) : returns.findByNumber(idOrNumber)).orElseThrow(DistributorException::notFound);
    }

    private static StoredFileView view(DistributorReturnPhoto photo) {
        return new StoredFileView(photo.getId(), photo.getFileName(), photo.getContentType(), photo.getSizeBytes(),
                photo.getCreatedAt());
    }

    List<RmaView> views(List<DistributorReturn> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(DistributorReturn::getId).toList();
        Map<UUID, List<DistributorReturnEvent>> history = events.findByReturnIdInOrderByOccurredAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorReturnEvent::getReturnId));
        Map<UUID, List<DistributorReturnPhoto>> photosByReturn = photos.findByReturnIdInOrderByCreatedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorReturnPhoto::getReturnId));
        Map<UUID, String> orderNumbers = orders.findByIdIn(list.stream().map(DistributorReturn::getOrderId).distinct().toList())
                .stream().collect(Collectors.toMap(DistributorOrder::getId, DistributorOrder::getNumber));
        Map<UUID, DistributorCreditNote> notes = creditNoteMap(list);
        List<RmaView> out = new ArrayList<>();
        for (DistributorReturn r : list) {
            DistributorCreditNote note = r.getCreditNoteId() == null ? null : notes.get(r.getCreditNoteId());
            out.add(new RmaView(r.getNumber(), r.getId(), r.getCreatedAt(), r.getCreatedByName(), orderNumbers.get(r.getOrderId()),
                    r.getLineKey(), r.getProductName(), r.getSku(), serialsOf(r), r.getQuantity(), r.getReason().api(),
                    r.getDescription(), photosByReturn.getOrDefault(r.getId(), List.of()).stream()
                    .map(DistributorReturnService::view).toList(), r.getResolution().api(), r.getStatus().api(),
                    r.getOutcome() == null ? null : r.getOutcome().api(),
                    history.getOrDefault(r.getId(), List.of()).stream().map(e -> new EventView(e.getStatus().api(),
                            e.getOccurredAt(), e.getOutcome() == null ? null : e.getOutcome().api(), e.getNote())).toList(),
                    note == null ? null : note.getNumber(), note == null ? null : Money.of(note.getAmount()),
                    r.getRejectionReason(), Money.of(r.getUnitPrice())));
        }
        return out;
    }

    private Map<UUID, DistributorCreditNote> creditNoteMap(List<DistributorReturn> list) {
        List<UUID> noteIds = list.stream().map(DistributorReturn::getCreditNoteId).filter(Objects::nonNull).toList();
        if (noteIds.isEmpty()) return Map.of();
        return creditNotes.byIds(noteIds);
    }

    private List<AdminRmaView> adminViews(List<DistributorReturn> list) {
        List<RmaView> views = views(list);
        Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorReturn::getCompanyId)
                .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId)
                .filter(Objects::nonNull).distinct().toList()).stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        List<AdminRmaView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            DistributorCompany company = byId.get(list.get(i).getCompanyId());
            out.add(new AdminRmaView(views.get(i), company == null ? null
                    : new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId()))));
        }
        return out;
    }

    static UUID parseUuid(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String cut(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
