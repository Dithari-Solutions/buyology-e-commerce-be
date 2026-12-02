package com.buyology.ecommerce.distributor.quote;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutLineInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipToInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorCheckoutService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderViews;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedCart;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedLine;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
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
 * Quote requests (RFQ). The distributor asks for prices on catalog items and packages; Dithari's B2B desk offers
 * prices with a validity date and terms, or declines; the distributor counter-offers, declines, or accepts, and
 * accepting places the order at the offered prices (DistributorCheckoutService.placeQuoted). Both sides can write
 * on the thread while it is open.
 */
@Service
public class DistributorQuoteService {

    public static final String PREFIX = "Q";
    static final String DITHARI_DESK = "Dithari B2B desk";
    static final int MAX_ITEMS = 50;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NewItemInput(String kind, UUID itemId, Integer quantity, BigDecimal targetUnitPrice) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NewQuoteInput(List<NewItemInput> items, String neededBy, String notes) {}

    public record MessageInput(String body) {}

    public record CounterInput(Map<String, BigDecimal> prices, String body) {}

    public record DeclineInput(String reason) {}

    public record OfferInput(Map<String, BigDecimal> prices, String validUntil, String terms, String body) {}

    /** The checkout fields of an accepted quote's order: a CheckoutInput without lines (they come from the quote). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AcceptInput(String deliveryOption, String purchaseOrder, String notes, String incoterm, ShipToInput shipTo,
                              String requestedDeliveryDate, Boolean allowPartialShipments, String paymentMethod) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ItemView(String kind, UUID itemId, String sku, String name, String image, int quantity,
                           BigDecimal yourUnitPrice, BigDecimal targetUnitPrice, BigDecimal offeredUnitPrice,
                           BigDecimal counterUnitPrice) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessageView(UUID id, Instant at, String from, String authorName, String kind, String body, String status) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QuoteView(String id, UUID uuid, Instant createdAt, String createdBy, String status, String currency,
                            List<ItemView> items, String neededBy, String notes, String validUntil, String terms,
                            List<MessageView> messages, String orderId, String declineReason) {}

    public record CompanyRef(UUID id, String name, String countryCode) {}

    public record AdminQuoteView(@JsonUnwrapped QuoteView quote, CompanyRef company) {}

    public record AcceptedView(QuoteView quote, OrderView order) {}

    private final DistributorQuoteRepository quotes;
    private final DistributorQuoteItemRepository items;
    private final DistributorQuoteMessageRepository messages;
    private final DistributorPricingService pricing;
    private final DistributorCheckoutService checkout;
    private final DistributorOrderViews orderViews;
    private final DistributorOrderRepository orders;
    private final CompanyContextResolver contexts;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DocumentNumbers numbers;
    private final DistributorNotifier notifier;
    private final DistributorCommerceMailer mailer;
    private final DistributorAudit audit;

    public DistributorQuoteService(DistributorQuoteRepository quotes, DistributorQuoteItemRepository items,
                                   DistributorQuoteMessageRepository messages, DistributorPricingService pricing,
                                   DistributorCheckoutService checkout, DistributorOrderViews orderViews,
                                   DistributorOrderRepository orders, CompanyContextResolver contexts,
                                   DistributorCompanyRepository companies, CountryRepository countries,
                                   DocumentNumbers numbers, DistributorNotifier notifier, DistributorCommerceMailer mailer,
                                   DistributorAudit audit) {
        this.quotes = quotes;
        this.items = items;
        this.messages = messages;
        this.pricing = pricing;
        this.checkout = checkout;
        this.orderViews = orderViews;
        this.orders = orders;
        this.contexts = contexts;
        this.companies = companies;
        this.countries = countries;
        this.numbers = numbers;
        this.notifier = notifier;
        this.mailer = mailer;
        this.audit = audit;
    }

    static LocalDate today() {
        return LocalDate.now(BusinessZone.ID);
    }

    /** What the dashboard reads: an offer past its day is "expired"; a converted quote was also accepted. */
    static String status(DistributorQuote quote, LocalDate today) {
        if (quote.getStatus() == DistributorQuote.Status.OFFERED && quote.getValidUntil() != null
                && quote.getValidUntil().isBefore(today)) {
            return "expired";
        }
        return quote.getStatus().name().toLowerCase(Locale.ROOT);
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<QuoteView> list(UUID companyId, String status) {
        LocalDate today = today();
        String filter = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        return views(quotes.findByCompanyIdOrderByCreatedAtDesc(companyId).stream()
                .filter(q -> filter == null || filter.equals(status(q, today))).toList(), today);
    }

    @Transactional(readOnly = true)
    public QuoteView get(UUID companyId, String idOrNumber) {
        return views(List.of(find(companyId, idOrNumber)), today()).get(0);
    }

    @Transactional
    public QuoteView request(DistributorPrincipal principal, NewQuoteInput input) {
        if (input == null || input.items() == null || input.items().isEmpty()) {
            throw DistributorException.badRequest("no_items", "Add the items to quote");
        }
        if (input.items().size() > MAX_ITEMS) throw DistributorException.invalid("items", "A quote has up to 50 items");
        Set<String> seen = new HashSet<>();
        List<CheckoutLineInput> lines = new ArrayList<>();
        Map<String, BigDecimal> targets = new LinkedHashMap<>();
        for (NewItemInput item : input.items()) {
            DistributorOrderLine.Kind kind = item == null ? null : DistributorOrderLine.Kind.fromApi(item.kind());
            int quantity = item == null || item.quantity() == null ? 0 : item.quantity();
            if (kind == null || item.itemId() == null || quantity < 1 || quantity > DistributorPricingService.MAX_QUANTITY) {
                throw DistributorException.invalid("items", "Each item needs a kind, an item and a quantity");
            }
            String key = kind.api() + ":" + item.itemId();
            if (!seen.add(key)) throw DistributorException.invalid("items", "An item appears twice");
            if (item.targetUnitPrice() != null) {
                if (item.targetUnitPrice().signum() < 0 || item.targetUnitPrice().compareTo(Money.MAX_AMOUNT) > 0
                        || !Money.hasCents(item.targetUnitPrice())) {
                    throw DistributorException.invalid("items", "A target price is 0 or more with at most 2 decimals");
                }
                targets.put(key, Money.of(item.targetUnitPrice()));
            }
            lines.add(new CheckoutLineInput(kind.api(), item.itemId(), quantity, null));
        }
        LocalDate neededBy = optionalDate(input.neededBy(), "neededBy");
        if (neededBy != null && neededBy.isBefore(today())) throw DistributorException.invalid("neededBy", "Choose a day from today");
        String notes = text(input.notes(), 1000, "notes");

        var context = contexts.of(principal.companyId());
        PricedCart cart = pricing.price(principal.companyId(), context.countryCode(), lines, DeliveryOption.STANDARD);
        // Asking for more than is in stock, or less than the minimum, is what a quote is for; an item that is
        // not offered at all is not.
        cart.problems().stream()
                .filter(p -> "item_unavailable".equals(p.code()) || "package_unavailable".equals(p.code()) || "order_invalid".equals(p.code()))
                .findFirst().ifPresent(p -> { throw p.toException(); });

        Instant now = Instant.now();
        DistributorQuote quote = new DistributorQuote();
        quote.setNumber(numbers.next(PREFIX));
        quote.setCompanyId(principal.companyId());
        quote.setRequestedByMemberId(principal.memberId());
        quote.setRequestedByName(principal.name());
        quote.setStatus(DistributorQuote.Status.REQUESTED);
        quote.setNeededBy(neededBy);
        quote.setNotes(notes);
        quote.setCurrency(cart.currency());
        DistributorQuote saved = quotes.save(quote);
        List<DistributorQuoteItem> rows = new ArrayList<>();
        int position = 0;
        for (PricedLine line : cart.lines()) {
            DistributorQuoteItem row = new DistributorQuoteItem();
            row.setQuoteId(saved.getId());
            row.setPosition(position++);
            row.setKind(line.kind());
            row.setItemId(line.itemId());
            row.setSku(cut(line.sku(), 140));
            row.setName(cut(line.name() == null ? line.sku() : line.name(), 255));
            row.setImageUrl(line.image());
            row.setQuantity(line.quantity());
            row.setYourUnitPrice(Money.of(line.unitPrice()));
            row.setTargetUnitPrice(targets.get(line.kind().api() + ":" + line.itemId()));
            rows.add(row);
        }
        items.saveAll(rows);
        messages.save(new DistributorQuoteMessage(saved.getId(), DistributorQuoteMessage.Side.DISTRIBUTOR, principal.name(),
                principal.memberId(), DistributorQuoteMessage.Kind.REQUEST, notes, null, now));
        audit.success("DISTRIBUTOR_QUOTE_REQUEST", "DistributorQuote", saved.getId(), "number", saved.getNumber(),
                "count", rows.size());
        mailer.staffQuote(companyName(saved.getCompanyId()), saved.getNumber(), "asked for a quote on " + rows.size() + " item(s)");
        return views(List.of(saved), today()).get(0);
    }

    @Transactional
    public QuoteView message(DistributorPrincipal principal, String idOrNumber, MessageInput input) {
        DistributorQuote quote = find(principal.companyId(), idOrNumber);
        requireOpen(quote);
        String body = required(input == null ? null : input.body(), 2000, "body");
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DISTRIBUTOR, principal.name(),
                principal.memberId(), DistributorQuoteMessage.Kind.MESSAGE, body, null, Instant.now()));
        audit.success("DISTRIBUTOR_QUOTE_MESSAGE", "DistributorQuote", quote.getId());
        mailer.staffQuote(companyName(quote.getCompanyId()), quote.getNumber(), "wrote on the quote");
        return views(List.of(quote), today()).get(0);
    }

    @Transactional
    public QuoteView counter(DistributorPrincipal principal, String idOrNumber, CounterInput input) {
        DistributorQuote quote = find(principal.companyId(), idOrNumber);
        requireLiveOffer(quote);
        if (input == null || input.prices() == null || input.prices().isEmpty()) {
            throw DistributorException.invalid("prices", "Send your prices");
        }
        List<DistributorQuoteItem> rows = items.findByQuoteIdInOrderByPositionAsc(List.of(quote.getId()));
        Map<String, DistributorQuoteItem> byItem = rows.stream()
                .collect(Collectors.toMap(r -> r.getItemId().toString(), Function.identity(), (a, b) -> a));
        input.prices().forEach((itemId, price) -> {
            DistributorQuoteItem row = byItem.get(itemId);
            if (row == null) throw DistributorException.invalid("prices", "An item is not in this quote");
            requirePrice(price, "prices");
        });
        for (DistributorQuoteItem row : rows) {
            BigDecimal price = input.prices().get(row.getItemId().toString());
            row.setCounterUnitPrice(price != null ? Money.of(price) : row.getOfferedUnitPrice());
        }
        items.saveAll(rows);
        String body = input.body() == null || input.body().isBlank() ? null : required(input.body(), 2000, "body");
        quote.setStatus(DistributorQuote.Status.COUNTERED);
        quotes.save(quote);
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DISTRIBUTOR, principal.name(),
                principal.memberId(), DistributorQuoteMessage.Kind.COUNTER, body, null, Instant.now()));
        audit.success("DISTRIBUTOR_QUOTE_COUNTER", "DistributorQuote", quote.getId());
        mailer.staffQuote(companyName(quote.getCompanyId()), quote.getNumber(), "sent a counter-offer");
        return views(List.of(quote), today()).get(0);
    }

    @Transactional
    public AcceptedView accept(DistributorPrincipal principal, String idOrNumber, AcceptInput input) {
        DistributorQuote quote = find(principal.companyId(), idOrNumber);
        requireLiveOffer(quote);
        if (input == null) throw DistributorException.invalid("body", "Send the order details");
        List<DistributorQuoteItem> rows = items.findByQuoteIdInOrderByPositionAsc(List.of(quote.getId()));
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        List<CheckoutLineInput> lines = new ArrayList<>();
        for (DistributorQuoteItem row : rows) {
            if (!Money.positive(row.getOfferedUnitPrice())) {
                throw DistributorException.conflict("not_offered", "This quote has no offer to accept");
            }
            prices.put(row.key(), row.getOfferedUnitPrice());
            lines.add(new CheckoutLineInput(row.getKind().api(), row.getItemId(), row.getQuantity(), null));
        }
        CheckoutInput order = new CheckoutInput(lines, input.deliveryOption(), input.purchaseOrder(), input.notes(),
                input.incoterm(), input.shipTo(), input.requestedDeliveryDate(), input.allowPartialShipments(),
                input.paymentMethod());
        DistributorOrder placed = checkout.placeQuoted(principal, order,
                new DistributorPricingService.QuoteTerms(quote.getId(), quote.getNumber(), prices));
        Instant now = Instant.now();
        quote.setStatus(DistributorQuote.Status.CONVERTED);
        quote.setOrderId(placed.getId());
        quotes.save(quote);
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DISTRIBUTOR, principal.name(),
                principal.memberId(), DistributorQuoteMessage.Kind.STATUS, null, "accepted", now));
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DISTRIBUTOR, principal.name(),
                principal.memberId(), DistributorQuoteMessage.Kind.STATUS, "Order " + placed.getNumber(), "converted", now));
        audit.success("DISTRIBUTOR_QUOTE_ACCEPT", "DistributorQuote", quote.getId(), "order", placed.getNumber());
        mailer.staffQuote(companyName(quote.getCompanyId()), quote.getNumber(), "accepted the offer as order " + placed.getNumber());
        return new AcceptedView(views(List.of(quote), today()).get(0), orderViews.view(placed));
    }

    @Transactional
    public QuoteView decline(DistributorPrincipal principal, String idOrNumber, DeclineInput input) {
        DistributorQuote quote = find(principal.companyId(), idOrNumber);
        if (!isOpen(quote)) throw DistributorException.conflict("not_open", "This quote is closed");
        String reason = input == null || input.reason() == null || input.reason().isBlank() ? null
                : required(input.reason(), 500, "reason");
        quote.setStatus(DistributorQuote.Status.DECLINED);
        quote.setDeclineReason(reason);
        quotes.save(quote);
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DISTRIBUTOR, principal.name(),
                principal.memberId(), DistributorQuoteMessage.Kind.STATUS, reason, "declined", Instant.now()));
        audit.success("DISTRIBUTOR_QUOTE_DECLINE", "DistributorQuote", quote.getId(), "by", "distributor");
        mailer.staffQuote(companyName(quote.getCompanyId()), quote.getNumber(), "declined the quote");
        return views(List.of(quote), today()).get(0);
    }

    // ── Dithari ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminQuoteView> adminList(UUID companyId, String status) {
        LocalDate today = today();
        String filter = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        return adminViews(quotes.findForAdmin(companyId, PageRequest.of(0, 500)).stream()
                .filter(q -> filter == null || filter.equals(status(q, today))).toList(), today);
    }

    @Transactional(readOnly = true)
    public AdminQuoteView adminGet(String idOrNumber) {
        return adminViews(List.of(findAny(idOrNumber)), today()).get(0);
    }

    @Transactional
    public AdminQuoteView offer(String idOrNumber, OfferInput input, UUID adminId) {
        DistributorQuote quote = findAny(idOrNumber);
        // An offer past its day can be renewed with a new one: "quote_expired" tells the distributor to ask for that.
        boolean expiredOffer = quote.getStatus() == DistributorQuote.Status.OFFERED && quote.getValidUntil() != null
                && quote.getValidUntil().isBefore(today());
        if (quote.getStatus() != DistributorQuote.Status.REQUESTED && quote.getStatus() != DistributorQuote.Status.COUNTERED
                && !expiredOffer) {
            throw DistributorException.conflict("nothing_to_answer",
                    "Only a new request, a counter-offer or an expired offer can be answered");
        }
        if (input == null || input.prices() == null) throw DistributorException.invalid("prices", "Price every item");
        List<DistributorQuoteItem> rows = items.findByQuoteIdInOrderByPositionAsc(List.of(quote.getId()));
        for (DistributorQuoteItem row : rows) {
            BigDecimal price = input.prices().get(row.getItemId().toString());
            if (price == null) throw DistributorException.invalid("prices", "Price every item (" + row.getSku() + ")");
            requirePrice(price, "prices");
            row.setOfferedUnitPrice(Money.of(price));
        }
        if (input.prices().size() != rows.size()) throw DistributorException.invalid("prices", "An item is not in this quote");
        LocalDate validUntil = optionalDate(input.validUntil(), "validUntil");
        LocalDate today = today();
        if (validUntil == null || validUntil.isBefore(today) || validUntil.isAfter(today.plusDays(90))) {
            throw DistributorException.invalid("validUntil", "The offer is valid until a day from today to 90 days ahead");
        }
        String terms = text(input.terms(), 1000, "terms");
        String body = text(input.body(), 2000, "body");
        items.saveAll(rows);
        quote.setStatus(DistributorQuote.Status.OFFERED);
        quote.setValidUntil(validUntil);
        quote.setTerms(terms);
        quotes.save(quote);
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DITHARI, DITHARI_DESK, adminId,
                DistributorQuoteMessage.Kind.OFFER, body, null, Instant.now()));
        audit.success("DISTRIBUTOR_QUOTE_OFFER", "DistributorQuote", quote.getId(), "to", validUntil.toString());
        tellDistributor(quote, "offered", "The offer is valid until the end of " + validUntil + " (Dubai time).");
        return adminViews(List.of(quote), today).get(0);
    }

    @Transactional
    public AdminQuoteView adminDecline(String idOrNumber, DeclineInput input, UUID adminId) {
        DistributorQuote quote = findAny(idOrNumber);
        if (!isOpen(quote)) throw DistributorException.conflict("not_open", "This quote is closed");
        if (input == null || input.reason() == null || input.reason().isBlank()) {
            throw DistributorException.badRequest("reason_required", "Give a reason");
        }
        String reason = required(input.reason(), 500, "reason");
        quote.setStatus(DistributorQuote.Status.DECLINED);
        quote.setDeclineReason(reason);
        quotes.save(quote);
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DITHARI, DITHARI_DESK, adminId,
                DistributorQuoteMessage.Kind.STATUS, reason, "declined", Instant.now()));
        audit.success("DISTRIBUTOR_QUOTE_DECLINE", "DistributorQuote", quote.getId(), "by", "dithari");
        tellDistributor(quote, "declined", reason);
        return adminViews(List.of(quote), today()).get(0);
    }

    @Transactional
    public AdminQuoteView adminMessage(String idOrNumber, MessageInput input, UUID adminId) {
        DistributorQuote quote = findAny(idOrNumber);
        requireOpen(quote);
        String body = required(input == null ? null : input.body(), 2000, "body");
        messages.save(new DistributorQuoteMessage(quote.getId(), DistributorQuoteMessage.Side.DITHARI, DITHARI_DESK, adminId,
                DistributorQuoteMessage.Kind.MESSAGE, body, null, Instant.now()));
        audit.success("DISTRIBUTOR_QUOTE_MESSAGE", "DistributorQuote", quote.getId(), "by", "dithari");
        tellDistributor(quote, "message", body);
        return adminViews(List.of(quote), today()).get(0);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private void tellDistributor(DistributorQuote quote, String status, String detail) {
        Set<String> to = notifier.fanOut(quote.getCompanyId(), DistributorNotifier.QUOTE_UPDATED,
                DistributorNotifier.params("quoteId", quote.getNumber(), "status", status), "/quotes/" + quote.getNumber(),
                notifier.team(quote.getCompanyId(), quote.getRequestedByMemberId(), DistributorMember.Role.OWNER));
        mailer.quoteUpdated(to, quote.getNumber(), status, detail);
    }

    private static boolean isOpen(DistributorQuote quote) {
        return quote.getStatus() == DistributorQuote.Status.REQUESTED || quote.getStatus() == DistributorQuote.Status.OFFERED
                || quote.getStatus() == DistributorQuote.Status.COUNTERED;
    }

    private static void requireOpen(DistributorQuote quote) {
        if (!isOpen(quote)) throw DistributorException.conflict("quote_closed", "This quote is closed");
    }

    private static void requireLiveOffer(DistributorQuote quote) {
        if (quote.getStatus() != DistributorQuote.Status.OFFERED) {
            throw DistributorException.conflict("not_offered", "There is no offer to answer on this quote");
        }
        if (quote.getValidUntil() != null && quote.getValidUntil().isBefore(today())) {
            throw DistributorException.conflict("quote_expired", "The offer has expired; ask Dithari to renew it");
        }
    }

    private static void requirePrice(BigDecimal price, String field) {
        if (!Money.positive(price) || price.compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(price)) {
            throw DistributorException.invalid(field, "A price is above 0 with at most 2 decimals");
        }
    }

    private DistributorQuote find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? quotes.findByIdAndCompanyId(uuid, companyId) : quotes.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    private DistributorQuote findAny(String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? quotes.findById(uuid) : quotes.findByNumber(idOrNumber)).orElseThrow(DistributorException::notFound);
    }

    private String companyName(UUID companyId) {
        return companies.findById(companyId).map(DistributorCompany::getName).orElse("A distributor");
    }

    List<QuoteView> views(List<DistributorQuote> list, LocalDate today) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(DistributorQuote::getId).toList();
        Map<UUID, List<DistributorQuoteItem>> itemsByQuote = items.findByQuoteIdInOrderByPositionAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorQuoteItem::getQuoteId));
        Map<UUID, List<DistributorQuoteMessage>> messagesByQuote = messages.findByQuoteIdInOrderByCreatedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorQuoteMessage::getQuoteId));
        Map<UUID, String> orderNumbers = orders.findByIdIn(list.stream().map(DistributorQuote::getOrderId)
                        .filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(DistributorOrder::getId, DistributorOrder::getNumber));
        List<QuoteView> out = new ArrayList<>();
        for (DistributorQuote q : list) {
            out.add(new QuoteView(q.getNumber(), q.getId(), q.getCreatedAt(), q.getRequestedByName(), status(q, today),
                    q.getCurrency(),
                    itemsByQuote.getOrDefault(q.getId(), List.of()).stream().map(i -> new ItemView(i.getKind().api(),
                            i.getItemId(), i.getSku(), i.getName(), i.getImageUrl(), i.getQuantity(), Money.of(i.getYourUnitPrice()),
                            i.getTargetUnitPrice(), i.getOfferedUnitPrice(), i.getCounterUnitPrice())).toList(),
                    q.getNeededBy() == null ? null : q.getNeededBy().toString(), q.getNotes(),
                    q.getValidUntil() == null ? null : q.getValidUntil().toString(), q.getTerms(),
                    messagesByQuote.getOrDefault(q.getId(), List.of()).stream().map(m -> new MessageView(m.getId(),
                            m.getCreatedAt(), m.getSide() == DistributorQuoteMessage.Side.DITHARI ? "dithari" : "reseller",
                            m.getAuthorName(), m.getKind().api(), m.getBody(), m.getStatus())).toList(),
                    q.getOrderId() == null ? null : orderNumbers.get(q.getOrderId()), q.getDeclineReason()));
        }
        return out;
    }

    private List<AdminQuoteView> adminViews(List<DistributorQuote> list, LocalDate today) {
        List<QuoteView> views = views(list, today);
        Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorQuote::getCompanyId)
                .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId)
                .filter(Objects::nonNull).distinct().toList()).stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        List<AdminQuoteView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            DistributorCompany company = byId.get(list.get(i).getCompanyId());
            out.add(new AdminQuoteView(views.get(i), company == null ? null
                    : new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId()))));
        }
        return out;
    }

    private static LocalDate optionalDate(String value, String field) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw DistributorException.invalid(field, field + " must be YYYY-MM-DD");
        }
    }

    private static String text(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > max) throw DistributorException.invalid(field, field + " is " + max + " characters at most");
        return trimmed;
    }

    private static String required(String value, int max, String field) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) throw DistributorException.invalid(field, field + " is required");
        if (trimmed.length() > max) throw DistributorException.invalid(field, field + " is " + max + " characters at most");
        return trimmed;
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
