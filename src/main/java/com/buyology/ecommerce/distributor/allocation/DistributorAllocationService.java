package com.buyology.ecommerce.distributor.allocation;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderCancelledEvent;
import com.buyology.ecommerce.distributor.order.service.DistributorStockLock;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Allocations: units Dithari reserves for one distributor at an agreed price until a day. Dithari creates,
 * extends and ends them; the distributor orders from them at the agreed price (checkout lines with an
 * {@code allocationId}, capped at what is left) or releases units back. While active, an allocation's remaining
 * units are held out of the general catalog stock (DistributorCatalogService.reserved), so nobody else can
 * order them.
 */
@Service
public class DistributorAllocationService {

    private static final Logger log = LoggerFactory.getLogger(DistributorAllocationService.class);
    public static final String PREFIX = "AL";
    public static final int EXPIRING_WITHIN_DAYS = 7;
    public static final int MAX_UNITS = 100_000;
    static final String DITHARI = "Dithari";
    private static final List<String> STATUS_ORDER = List.of("expiring", "active", "expired", "fully_ordered", "released");

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HistoryView(String type, Instant at, int units, String orderId, String by, String note) {}

    public record AllocationView(String id, UUID uuid, Instant createdAt, UUID productId, String sku, String name,
                                 String image, String brand, String category, String grade, int allocatedUnits,
                                 int orderedUnits, int releasedUnits, int remainingUnits, BigDecimal unitPrice,
                                 BigDecimal listUnitPrice, String currency, String reservedUntil, long daysLeft,
                                 String status, List<HistoryView> history, String note) {}

    public record CompanyRef(UUID id, String name, String countryCode) {}

    public record AdminAllocationView(@JsonUnwrapped AllocationView allocation, CompanyRef company) {}

    public record CreateInput(UUID companyId, UUID catalogItemId, String itemCode, Integer units, BigDecimal unitPrice,
                              String reservedUntil, String note) {}

    public record ExtendInput(String reservedUntil) {}

    public record ExpireInput(String note) {}

    public record ReleaseInput(Integer units, String note) {}

    private final DistributorAllocationRepository allocations;
    private final DistributorAllocationEventRepository events;
    private final DistributorCatalogItemRepository catalogItems;
    private final DistributorCatalogService catalog;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DistributorOrderLineRepository orderLines;
    private final DistributorOrderRepository orders;
    private final DistributorStockLock stockLock;
    private final DocumentNumbers numbers;
    private final DistributorNotifier notifier;
    private final DistributorCommerceMailer mailer;
    private final DistributorAudit audit;
    private final TransactionTemplate tx;

    public DistributorAllocationService(DistributorAllocationRepository allocations, DistributorAllocationEventRepository events,
                                        DistributorCatalogItemRepository catalogItems, DistributorCatalogService catalog,
                                        DistributorCompanyRepository companies, CountryRepository countries,
                                        DistributorOrderLineRepository orderLines, DistributorOrderRepository orders,
                                        DistributorStockLock stockLock, DocumentNumbers numbers, DistributorNotifier notifier,
                                        DistributorCommerceMailer mailer, DistributorAudit audit,
                                        PlatformTransactionManager transactionManager) {
        this.allocations = allocations;
        this.events = events;
        this.catalogItems = catalogItems;
        this.catalog = catalog;
        this.companies = companies;
        this.countries = countries;
        this.orderLines = orderLines;
        this.orders = orders;
        this.stockLock = stockLock;
        this.numbers = numbers;
        this.notifier = notifier;
        this.mailer = mailer;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    static LocalDate today() {
        return LocalDate.now(BusinessZone.ID);
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AllocationView> list(UUID companyId) {
        LocalDate today = today();
        return views(allocations.findByCompanyIdOrderByCreatedAtDesc(companyId), today).stream()
                .sorted(Comparator.comparingInt((AllocationView v) -> STATUS_ORDER.indexOf(v.status()))
                        .thenComparing(AllocationView::reservedUntil))
                .toList();
    }

    @Transactional(readOnly = true)
    public AllocationView get(UUID companyId, String idOrNumber) {
        return views(List.of(find(companyId, idOrNumber)), today()).get(0);
    }

    @Transactional
    public AllocationView release(DistributorPrincipal principal, String idOrNumber, ReleaseInput input) {
        DistributorAllocation allocation = find(principal.companyId(), idOrNumber);
        LocalDate today = today();
        if (!allocation.holds(today)) {
            throw DistributorException.conflict("allocation_unavailable", "This allocation has ended")
                    .with("allocationId", allocation.getNumber());
        }
        int units = input == null || input.units() == null ? 0 : input.units();
        if (units < 1) throw DistributorException.badRequest("allocation_units", "Release at least one unit");
        if (units > allocation.remaining()) {
            throw DistributorException.conflict("allocation_exceeded", "Only " + allocation.remaining() + " unit(s) are left")
                    .with("allocationId", allocation.getNumber()).with("remaining", allocation.remaining());
        }
        String note = input.note() == null || input.note().isBlank() ? null : input.note().trim();
        if (note != null && note.length() > 300) throw DistributorException.invalid("note", "The note is 300 characters at most");
        allocation.setReleasedUnits(allocation.getReleasedUnits() + units);
        allocations.save(allocation);
        events.save(new DistributorAllocationEvent(allocation.getId(), DistributorAllocationEvent.Type.RELEASED, units, null,
                null, principal.name(), note, Instant.now()));
        audit.success("DISTRIBUTOR_ALLOCATION_RELEASE", "DistributorAllocation", allocation.getId(), "count", units);
        return views(List.of(allocation), today).get(0);
    }

    // ── admin ───────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminAllocationView> adminList(UUID companyId, String status, String q) {
        LocalDate today = today();
        String filter = status == null || status.isBlank() ? "all" : status.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("all", "active", "expired").contains(filter)) {
            throw DistributorException.invalid("status", "status must be active, expired or all");
        }
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<DistributorAllocation> list = allocations.findForAdmin(companyId, PageRequest.of(0, 1000)).stream()
                .filter(a -> switch (filter) {
                    case "active" -> a.holds(today);
                    case "expired" -> a.getStatus() == DistributorAllocation.Status.EXPIRED || a.getReservedUntil().isBefore(today);
                    default -> true;
                })
                .filter(a -> needle.isEmpty() || a.getNumber().toLowerCase(Locale.ROOT).contains(needle)
                        || a.getItemCode().toLowerCase(Locale.ROOT).contains(needle)
                        || a.getName().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        return adminViews(list, today);
    }

    @Transactional(readOnly = true)
    public AdminAllocationView adminGet(String idOrNumber) {
        return adminViews(List.of(findAny(idOrNumber)), today()).get(0);
    }

    @Transactional
    public AdminAllocationView adminCreate(CreateInput input, UUID adminId) {
        if (input == null) throw DistributorException.invalid("body", "An allocation is required");
        if (input.companyId() == null) throw DistributorException.invalid("companyId", "Choose the distributor");
        DistributorCompany company = companies.findById(input.companyId())
                .orElseThrow(() -> DistributorException.invalid("companyId", "That distributor was not found"));
        if (!company.isActive()) {
            throw DistributorException.conflict("company_suspended", "The distributor is suspended");
        }
        DistributorCatalogItem item = input.catalogItemId() != null ? catalogItems.findById(input.catalogItemId()).orElse(null)
                : input.itemCode() == null || input.itemCode().isBlank() ? null
                : catalogItems.findByItemCode(input.itemCode().trim()).orElse(null);
        if (item == null || item.isRemovedFromErp() || item.isErpDisabled()) {
            throw DistributorException.badRequest("item_not_found", "That item is not in the distributor catalog")
                    .with("itemCode", input.itemCode());
        }
        int units = input.units() == null ? 0 : input.units();
        if (units < 1 || units > MAX_UNITS) throw DistributorException.invalid("units", "Allocate 1 to 100,000 units");
        BigDecimal price = input.unitPrice();
        if (!Money.positive(price) || price.compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(price)) {
            throw DistributorException.invalid("unitPrice", "The price must be above 0 with at most 2 decimals");
        }
        LocalDate today = today();
        LocalDate until = date(input.reservedUntil(), "reservedUntil");
        if (until.isBefore(today) || until.isAfter(today.plusDays(365))) {
            throw DistributorException.invalid("reservedUntil", "Reserve until today or a day within a year");
        }
        String note = input.note() == null || input.note().isBlank() ? null : input.note().trim();
        if (note != null && note.length() > 500) throw DistributorException.invalid("note", "The note is 500 characters at most");

        // The same lock checkout takes: the free units checked here cannot be ordered by someone else meanwhile.
        stockLock.acquire();
        int free = catalog.available(List.of(item)).getOrDefault(item.getItemCode(), 0);
        if (units > free) {
            throw DistributorException.conflict("insufficient_stock", "Only " + free + " unit(s) of " + item.getItemCode()
                    + " are free").with("sku", item.getItemCode()).with("requested", units).with("available", free);
        }
        DistributorAllocation allocation = new DistributorAllocation();
        allocation.setNumber(numbers.next(PREFIX));
        allocation.setCompanyId(company.getId());
        allocation.setCatalogItemId(item.getId());
        allocation.setItemCode(item.getItemCode());
        allocation.setName(cut(item.getName() == null ? item.getItemCode() : item.getName(), 255));
        allocation.setImageUrl(item.getImageUrl());
        allocation.setBrand(cut(item.getBrand(), 140));
        allocation.setCategory(cut(item.getItemGroup(), 140));
        allocation.setAllocatedUnits(units);
        allocation.setUnitPrice(Money.of(price));
        BigDecimal list = catalog.priceOf(item).amount();
        allocation.setListUnitPrice(list == null ? Money.of(price) : Money.of(list));
        allocation.setCurrency(catalog.currency());
        allocation.setReservedUntil(until);
        allocation.setStatus(DistributorAllocation.Status.ACTIVE);
        allocation.setNote(note);
        allocation.setCreatedBy(adminId);
        DistributorAllocation saved = allocations.save(allocation);
        events.save(new DistributorAllocationEvent(saved.getId(), DistributorAllocationEvent.Type.ALLOCATED, units, null, null,
                DITHARI, note, Instant.now()));
        audit.success("DISTRIBUTOR_ALLOCATION_CREATE", "DistributorAllocation", saved.getId(), "number", saved.getNumber(),
                "count", units, "price", saved.getUnitPrice());
        Set<String> to = notifier.fanOut(company.getId(), DistributorNotifier.ALLOCATION_CREATED,
                DistributorNotifier.params("allocationId", saved.getNumber(), "name", saved.getName(), "units", units,
                        "until", until.toString()), "/allocations",
                notifier.team(company.getId(), (UUID) null, DistributorMember.Role.OWNER, DistributorMember.Role.BUYER,
                        DistributorMember.Role.LOGISTICS));
        mailer.allocationCreated(to, saved.getNumber(), saved.getName(), units, until.toString());
        return adminViews(List.of(saved), today).get(0);
    }

    @Transactional
    public AdminAllocationView adminExtend(String idOrNumber, ExtendInput input, UUID adminId) {
        DistributorAllocation allocation = findAny(idOrNumber);
        LocalDate today = today();
        if (allocation.getStatus() != DistributorAllocation.Status.ACTIVE || allocation.getReservedUntil().isBefore(today)) {
            throw DistributorException.conflict("allocation_unavailable", "This allocation has ended");
        }
        LocalDate until = date(input == null ? null : input.reservedUntil(), "reservedUntil");
        if (!until.isAfter(allocation.getReservedUntil()) || until.isAfter(today.plusDays(365))) {
            throw DistributorException.invalid("reservedUntil", "Choose a later day, within a year");
        }
        long added = ChronoUnit.DAYS.between(allocation.getReservedUntil(), until);
        allocation.setReservedUntil(until);
        allocations.save(allocation);
        events.save(new DistributorAllocationEvent(allocation.getId(), DistributorAllocationEvent.Type.EXTENDED,
                allocation.remaining(), null, null, DITHARI, "Reserved until " + until + " (" + added + " more day(s))", Instant.now()));
        audit.success("DISTRIBUTOR_ALLOCATION_EXTEND", "DistributorAllocation", allocation.getId(), "to", until.toString());
        return adminViews(List.of(allocation), today).get(0);
    }

    @Transactional
    public AdminAllocationView adminExpire(String idOrNumber, ExpireInput input, UUID adminId) {
        DistributorAllocation allocation = findAny(idOrNumber);
        if (allocation.getStatus() != DistributorAllocation.Status.ACTIVE) {
            throw DistributorException.conflict("allocation_unavailable", "This allocation has already ended");
        }
        String note = input == null || input.note() == null || input.note().isBlank() ? null : cut(input.note().trim(), 500);
        end(allocation, note);
        audit.success("DISTRIBUTOR_ALLOCATION_EXPIRE", "DistributorAllocation", allocation.getId(), "count", allocation.remaining());
        return adminViews(List.of(allocation), today()).get(0);
    }

    /** Ends allocations after their last day; their remaining units go back to the general stock. */
    @Scheduled(fixedDelayString = "${distributor.allocation-sweep-interval-ms:3600000}", initialDelay = 300_000)
    public void expireLapsed() {
        try {
            List<UUID> lapsed = tx.execute(s -> allocations.findLapsed(today()).stream().map(DistributorAllocation::getId).toList());
            if (lapsed == null) return;
            for (UUID id : lapsed) {
                try {
                    tx.executeWithoutResult(s -> allocations.findById(id)
                            .filter(a -> a.getStatus() == DistributorAllocation.Status.ACTIVE && a.getReservedUntil().isBefore(today()))
                            .ifPresent(a -> end(a, null)));
                } catch (RuntimeException e) {
                    log.warn("[DISTRIBUTOR] could not end allocation {}: {}", id, e.toString());
                }
            }
        } catch (RuntimeException e) {
            log.warn("[DISTRIBUTOR] allocation expiry sweep failed: {}", e.toString());
        }
    }

    private void end(DistributorAllocation allocation, String note) {
        Instant now = Instant.now();
        int left = allocation.remaining();
        allocation.setStatus(DistributorAllocation.Status.EXPIRED);
        allocation.setEndedAt(now);
        allocations.save(allocation);
        events.save(new DistributorAllocationEvent(allocation.getId(), DistributorAllocationEvent.Type.EXPIRED, left, null, null,
                DITHARI, note, now));
    }

    // ── checkout ────────────────────────────────────────────────────────────────

    /** The company's allocations named by number or UUID; unknown or another company's are simply absent. */
    public Map<String, DistributorAllocation> resolve(UUID companyId, Collection<String> refs) {
        Map<String, DistributorAllocation> out = new LinkedHashMap<>();
        for (String ref : refs) {
            if (ref == null || ref.isBlank()) continue;
            String value = ref.trim();
            UUID uuid = parseUuid(value);
            (uuid != null ? allocations.findByIdAndCompanyId(uuid, companyId) : allocations.findByNumberAndCompanyId(value, companyId))
                    .ifPresent(a -> out.put(value, a));
        }
        return out;
    }

    /**
     * Books the units of an order's allocation lines against their allocations. Runs in the placing transaction,
     * under the stock lock, after pricing checked what is left.
     */
    public void recordOrdered(DistributorOrder order, Map<UUID, Integer> unitsByAllocation, String byName) {
        if (unitsByAllocation.isEmpty()) return;
        Instant now = Instant.now();
        for (DistributorAllocation allocation : allocations.findByIdIn(unitsByAllocation.keySet())) {
            int units = unitsByAllocation.getOrDefault(allocation.getId(), 0);
            if (units <= 0) continue;
            if (units > allocation.remaining()) {
                throw DistributorException.conflict("allocation_exceeded", "Only " + allocation.remaining()
                        + " unit(s) are left").with("allocationId", allocation.getNumber()).with("remaining", allocation.remaining());
            }
            allocation.setOrderedUnits(allocation.getOrderedUnits() + units);
            allocations.save(allocation);
            events.save(new DistributorAllocationEvent(allocation.getId(), DistributorAllocationEvent.Type.ORDERED, units,
                    order.getId(), order.getNumber(), byName == null ? "" : cut(byName, 160), null, now));
        }
    }

    /**
     * An order is cancelled (in its own transaction): its allocation units go back to their allocations while
     * those are still active, so the distributor can order them again. An ended allocation's units simply return
     * to the general stock with the order's release.
     */
    @EventListener
    public void onOrderCancelled(DistributorOrderCancelledEvent event) {
        List<DistributorOrderLine> lines = orderLines.findByOrderIdInOrderByPositionAsc(List.of(event.orderId())).stream()
                .filter(l -> l.getAllocationId() != null).toList();
        if (lines.isEmpty()) return;
        Map<UUID, Integer> units = new HashMap<>();
        lines.forEach(l -> units.merge(l.getAllocationId(), l.getQuantity(), Integer::sum));
        String number = orders.findById(event.orderId()).map(DistributorOrder::getNumber).orElse(null);
        LocalDate today = today();
        Instant now = Instant.now();
        for (DistributorAllocation allocation : allocations.findByIdIn(units.keySet())) {
            if (allocation.getStatus() != DistributorAllocation.Status.ACTIVE || allocation.getReservedUntil().isBefore(today)) {
                continue;
            }
            int back = Math.min(units.get(allocation.getId()), allocation.getOrderedUnits());
            if (back <= 0) continue;
            allocation.setOrderedUnits(allocation.getOrderedUnits() - back);
            allocations.save(allocation);
            events.save(new DistributorAllocationEvent(allocation.getId(), DistributorAllocationEvent.Type.ORDER_CANCELLED, back,
                    event.orderId(), number, DITHARI, null, now));
        }
    }

    /** Allocation numbers by id, for order views. */
    public Map<UUID, String> numbers(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        return allocations.findByIdIn(ids).stream()
                .collect(Collectors.toMap(DistributorAllocation::getId, DistributorAllocation::getNumber));
    }

    // ── views ───────────────────────────────────────────────────────────────────

    private DistributorAllocation find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? allocations.findByIdAndCompanyId(uuid, companyId) : allocations.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    private DistributorAllocation findAny(String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? allocations.findById(uuid) : allocations.findByNumber(idOrNumber))
                .orElseThrow(DistributorException::notFound);
    }

    static String status(DistributorAllocation a, LocalDate today) {
        if (a.remaining() == 0) return a.getReleasedUnits() > 0 ? "released" : "fully_ordered";
        if (a.getStatus() == DistributorAllocation.Status.EXPIRED || a.getReservedUntil().isBefore(today)) return "expired";
        return ChronoUnit.DAYS.between(today, a.getReservedUntil()) <= EXPIRING_WITHIN_DAYS ? "expiring" : "active";
    }

    List<AllocationView> views(List<DistributorAllocation> list, LocalDate today) {
        if (list.isEmpty()) return List.of();
        Map<UUID, List<DistributorAllocationEvent>> history = events.findByAllocationIdInOrderByOccurredAtAsc(
                list.stream().map(DistributorAllocation::getId).toList()).stream()
                .collect(Collectors.groupingBy(DistributorAllocationEvent::getAllocationId));
        List<AllocationView> out = new ArrayList<>();
        for (DistributorAllocation a : list) {
            out.add(new AllocationView(a.getNumber(), a.getId(), a.getCreatedAt(), a.getCatalogItemId(), a.getItemCode(),
                    a.getName(), a.getImageUrl(), a.getBrand(), a.getCategory(), null, a.getAllocatedUnits(),
                    a.getOrderedUnits(), a.getReleasedUnits(), a.remaining(), Money.of(a.getUnitPrice()),
                    Money.of(a.getListUnitPrice()), a.getCurrency(), a.getReservedUntil().toString(),
                    ChronoUnit.DAYS.between(today, a.getReservedUntil()), status(a, today),
                    history.getOrDefault(a.getId(), List.of()).stream().map(e -> new HistoryView(e.getType().api(),
                            e.getOccurredAt(), e.getUnits(), e.getOrderNumber(), e.getByName(), e.getNote())).toList(),
                    a.getNote()));
        }
        return out;
    }

    private List<AdminAllocationView> adminViews(List<DistributorAllocation> list, LocalDate today) {
        List<AllocationView> views = views(list, today);
        Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorAllocation::getCompanyId)
                .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId)
                .filter(Objects::nonNull).distinct().toList()).stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        List<AdminAllocationView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            DistributorCompany company = byId.get(list.get(i).getCompanyId());
            out.add(new AdminAllocationView(views.get(i), company == null ? null
                    : new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId()))));
        }
        return out;
    }

    private static LocalDate date(String value, String field) {
        if (value == null || value.isBlank()) throw DistributorException.invalid(field, field + " is required (YYYY-MM-DD)");
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw DistributorException.invalid(field, field + " must be YYYY-MM-DD");
        }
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
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
