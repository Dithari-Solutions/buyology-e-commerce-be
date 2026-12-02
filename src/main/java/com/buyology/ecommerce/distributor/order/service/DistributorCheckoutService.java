package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver.CompanyContext;
import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.ContentView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CreditView;
import com.buyology.ecommerce.distributor.order.OrderDtos.DeliveryOptionView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderLineView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.QuoteView;
import com.buyology.ecommerce.distributor.order.OrderDtos.TotalsView;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.domain.DistributorApprovalRequest;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderEvent;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderUnit;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.domain.Incoterm;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderEventRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedCart;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedLine;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.warehouse.DistributorWarehouse;
import com.buyology.ecommerce.distributor.warehouse.DistributorWarehouseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns a dashboard checkout into an order: validates it, re-prices it on the server, holds the stock
 * (under {@link DistributorStockLock}), checks the approval limit and the payment method, then writes
 * the order, its lines, its units per item and its invoice in one transaction.
 */
@Service
public class DistributorCheckoutService {

    /** A checkout that passed validation. {@code warehouse} is null for collection. */
    public record Validated(DeliveryOption delivery, Incoterm incoterm, DistributorPaymentMethod method,
                            DistributorWarehouse warehouse, LocalDate requestedDate, String purchaseOrder, String notes,
                            boolean allowPartialShipments) {}

    private final CompanyContextResolver contexts;
    private final DistributorWarehouseRepository warehouses;
    private final DistributorPricingService pricing;
    private final DistributorStockLock stockLock;
    private final DistributorInvoiceService invoiceService;
    private final DocumentNumbers numbers;
    private final DistributorOrderRepository orders;
    private final DistributorOrderLineRepository orderLines;
    private final DistributorOrderUnitRepository orderUnits;
    private final DistributorOrderEventRepository orderEvents;
    private final DistributorOrderViews views;
    private final StripeProperties stripe;
    private final DistributorMailer mailer;
    private final DistributorAudit audit;
    private final DistributorErpSyncService erpSync;
    private final ObjectMapper objectMapper;
    private final com.buyology.ecommerce.distributor.allocation.DistributorAllocationService allocations;
    private final com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier;

    public DistributorCheckoutService(CompanyContextResolver contexts, DistributorWarehouseRepository warehouses,
                                      DistributorPricingService pricing, DistributorStockLock stockLock,
                                      DistributorInvoiceService invoiceService, DocumentNumbers numbers,
                                      DistributorOrderRepository orders, DistributorOrderLineRepository orderLines,
                                      DistributorOrderUnitRepository orderUnits, DistributorOrderEventRepository orderEvents,
                                      DistributorOrderViews views, StripeProperties stripe, DistributorMailer mailer,
                                      DistributorAudit audit, DistributorErpSyncService erpSync, ObjectMapper objectMapper,
                                      com.buyology.ecommerce.distributor.allocation.DistributorAllocationService allocations,
                                      com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier) {
        this.allocations = allocations;
        this.notifier = notifier;
        this.contexts = contexts;
        this.warehouses = warehouses;
        this.pricing = pricing;
        this.stockLock = stockLock;
        this.invoiceService = invoiceService;
        this.numbers = numbers;
        this.orders = orders;
        this.orderLines = orderLines;
        this.orderUnits = orderUnits;
        this.orderEvents = orderEvents;
        this.views = views;
        this.stripe = stripe;
        this.mailer = mailer;
        this.audit = audit;
        this.erpSync = erpSync;
        this.objectMapper = objectMapper;
    }

    // ── quote ────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public QuoteView quote(DistributorPrincipal principal, CheckoutInput input) {
        CompanyContext context = contexts.of(principal.companyId());
        Validated checkout = validate(principal.companyId(), input, true, true);
        PricedCart cart = pricing.price(principal.companyId(), context.countryCode(), input.lines(), checkout.delivery());
        DistributorCompany company = context.company();
        DistributorInvoiceService.CreditState credit = invoiceService.creditState(company, Instant.now());
        List<DeliveryOptionView> options = new ArrayList<>();
        for (DeliveryOption option : DeliveryOption.values()) {
            options.add(new DeliveryOptionView(option.api(), pricing.deliveryFee(option), option.minDays(), option.maxDays()));
        }
        Map<String, Boolean> methods = new LinkedHashMap<>();
        methods.put("card", stripe.isUsable());
        methods.put("bank_transfer", true);
        methods.put("account", Money.positive(company.getCreditLimit()));
        boolean needsApproval = CheckoutRules.needsApproval(principal.role(), principal.approvalLimit(), cart.totals().total());
        return new QuoteView(lineViews(cart), totalsView(cart), cart.currency(), needsApproval,
                principal.role() == DistributorMember.Role.BUYER ? principal.approvalLimit() : null, options, methods,
                new CreditView(credit.limit(), credit.used(), credit.available()),
                cart.problems().stream().map(DistributorPricingService.Problem::asMap).toList());
    }

    // ── place ────────────────────────────────────────────────────────────────────

    @Transactional
    public OrderView placeOrder(DistributorPrincipal principal, CheckoutInput input) {
        CompanyContext context = contexts.of(principal.companyId());
        Validated checkout = validate(principal.companyId(), input, false, true);
        stockLock.acquire();
        PricedCart cart = priceOrRefuse(context, input, checkout);
        if (CheckoutRules.needsApproval(principal.role(), principal.approvalLimit(), cart.totals().total())) {
            throw DistributorException.conflict("approval_required",
                            "This order is above your approval limit; send it for approval instead")
                    .with("approvalLimit", principal.approvalLimit()).with("total", cart.totals().total());
        }
        checkPaymentMethod(checkout.method(), context.company(), cart.totals().total());
        DistributorOrder order = create(context, principal.memberId(), principal.name(), checkout, cart, null, null, null);
        return views.view(order);
    }

    /**
     * Places the order of an approved request, as its requester, at today's prices and stock. The request
     * date was checked when it was made, so it is not checked again (the dashboard does the same).
     */
    @Transactional
    public DistributorOrder placeApproved(DistributorApprovalRequest request, CheckoutInput input,
                                          DistributorPrincipal approver) {
        CompanyContext context = contexts.of(request.getCompanyId());
        Validated checkout = validate(request.getCompanyId(), input, false, false);
        stockLock.acquire();
        PricedCart cart = priceOrRefuse(context, input, checkout);
        checkPaymentMethod(checkout.method(), context.company(), cart.totals().total());
        return create(context, request.getRequestedByMemberId(), request.getRequestedByName(), checkout, cart,
                request, approver.memberId(), approver.name());
    }

    /**
     * Places the order of an accepted quote, at its offered prices, for the member accepting it. Everything else is
     * the ordinary checkout: the fields are validated, stock is held under the lock and checked now, the approval
     * limit and the payment method apply.
     */
    @Transactional
    public DistributorOrder placeQuoted(DistributorPrincipal principal, CheckoutInput input,
                                        DistributorPricingService.QuoteTerms terms) {
        CompanyContext context = contexts.of(principal.companyId());
        Validated checkout = validate(principal.companyId(), input, false, true);
        stockLock.acquire();
        PricedCart cart = pricing.price(context.company().getId(), context.countryCode(), input.lines(), checkout.delivery(),
                terms);
        if (!cart.ok()) throw cart.problems().get(0).toException();
        if (cart.lines().isEmpty()) throw DistributorException.badRequest("no_items", "The order has no items");
        if (CheckoutRules.needsApproval(principal.role(), principal.approvalLimit(), cart.totals().total())) {
            throw DistributorException.conflict("approval_required",
                            "This order is above your approval limit; ask an owner to accept the quote")
                    .with("approvalLimit", principal.approvalLimit()).with("total", cart.totals().total());
        }
        checkPaymentMethod(checkout.method(), context.company(), cart.totals().total());
        return create(context, principal.memberId(), principal.name(), checkout, cart, null, null, null, terms.quoteId());
    }

    /** Prices for an approval request (no stock is held); refuses on the first problem. */
    public PricedCart priceForRequest(DistributorPrincipal principal, CheckoutInput input) {
        CompanyContext context = contexts.of(principal.companyId());
        Validated checkout = validate(principal.companyId(), input, false, true);
        PricedCart cart = priceOrRefuse(context, input, checkout);
        checkPaymentMethod(checkout.method(), context.company(), cart.totals().total());
        return cart;
    }

    private PricedCart priceOrRefuse(CompanyContext context, CheckoutInput input, Validated checkout) {
        PricedCart cart = pricing.price(context.company().getId(), context.countryCode(), input.lines(), checkout.delivery());
        if (!cart.ok()) throw cart.problems().get(0).toException();
        if (cart.lines().isEmpty()) throw DistributorException.badRequest("no_items", "The order has no items");
        return cart;
    }

    void checkPaymentMethod(DistributorPaymentMethod method, DistributorCompany company, BigDecimal total) {
        switch (method) {
            case CARD -> {
                if (!stripe.isUsable()) {
                    throw DistributorException.conflict("card_payments_disabled",
                            "Card payments are not available yet; pay by bank transfer or on account");
                }
            }
            case ACCOUNT -> {
                String block = invoiceService.accountBlock(company, total, Instant.now());
                if (block != null) {
                    throw DistributorException.conflict(block, "account_overdue".equals(block)
                            ? "An invoice is more than 30 days overdue; pay it before ordering on account"
                            : "This order is above the credit available on your account");
                }
            }
            case BANK_TRANSFER -> {
                // Always offered: the order waits for the money.
            }
        }
    }

    private DistributorOrder create(CompanyContext context, UUID placedByMemberId, String placedByName,
                                    Validated checkout, PricedCart cart, DistributorApprovalRequest approval,
                                    UUID approverMemberId, String approverName) {
        return create(context, placedByMemberId, placedByName, checkout, cart, approval, approverMemberId, approverName, null);
    }

    private DistributorOrder create(CompanyContext context, UUID placedByMemberId, String placedByName,
                                    Validated checkout, PricedCart cart, DistributorApprovalRequest approval,
                                    UUID approverMemberId, String approverName, UUID quoteId) {
        DistributorCompany company = context.company();
        Instant now = Instant.now();
        DistributorOrder order = new DistributorOrder();
        order.setNumber(numbers.next(DocumentNumbers.ORDER));
        order.setCompanyId(company.getId());
        order.setPlacedByMemberId(placedByMemberId);
        order.setPlacedByName(placedByName);
        DistributorOrderStatus status = checkout.method() == DistributorPaymentMethod.ACCOUNT
                ? DistributorOrderStatus.PLACED : DistributorOrderStatus.AWAITING_PAYMENT;
        order.setStatus(status);
        if (status == DistributorOrderStatus.PLACED) order.setPlacedAt(now);
        order.setPaymentMethod(checkout.method());
        order.setPurchaseOrder(checkout.purchaseOrder());
        order.setNotes(checkout.notes());
        order.setIncoterm(checkout.incoterm());
        order.setDeliveryOption(checkout.delivery());
        order.setRequestedDeliveryDate(checkout.requestedDate());
        order.setAllowPartialShipments(checkout.allowPartialShipments());

        // Customer and billing from the company record, never from the request.
        order.setCustomerCompanyName(company.getName());
        order.setCustomerContactName(company.getContactName());
        order.setCustomerEmail(company.getContactEmail());
        order.setCustomerPhone(company.getContactPhone());
        order.setCustomerTaxId(company.getTaxId());
        order.setBillLine1(company.getAddressLine1());
        order.setBillLine2(company.getAddressLine2());
        order.setBillCity(company.getAddressCity());
        order.setBillRegion(company.getAddressRegion());
        order.setBillPostalCode(company.getAddressPostalCode());
        order.setBillCountry(company.getAddressCountry());

        DistributorWarehouse warehouse = checkout.warehouse();
        if (warehouse != null) {
            order.setShipToWarehouseId(warehouse.getId());
            order.setShipToName(warehouse.getName());
            order.setShipToCode(warehouse.getCode());
            order.setShipToContactName(warehouse.getContactName());
            order.setShipToContactPhone(warehouse.getContactPhone());
            order.setShipToReceivingHours(warehouse.getReceivingHours());
            order.setShipLine1(warehouse.getAddressLine1());
            order.setShipLine2(warehouse.getAddressLine2());
            order.setShipCity(warehouse.getCity());
            order.setShipRegion(warehouse.getRegion());
            order.setShipPostalCode(warehouse.getPostalCode());
            order.setShipCountry(warehouse.getCountry());
        }

        order.setCurrency(cart.currency());
        order.setSubtotal(cart.totals().subtotal());
        order.setShipping(cart.totals().shipping());
        order.setVatRate(cart.totals().vatRatePercent());
        order.setVat(cart.totals().vat());
        order.setTotal(cart.totals().total());
        if (approval != null) {
            order.setApprovalRequestId(approval.getId());
            order.setApprovedByMemberId(approverMemberId);
            order.setApprovedByName(approverName);
            order.setApprovedAt(now);
        }
        order.setQuoteId(quoteId);
        DistributorOrder saved = orders.save(order);

        List<DistributorOrderLine> lines = new ArrayList<>();
        int position = 0;
        for (PricedLine priced : cart.lines()) {
            DistributorOrderLine line = new DistributorOrderLine();
            line.setOrderId(saved.getId());
            line.setPosition(position++);
            line.setKind(priced.kind());
            if (priced.kind() == DistributorOrderLine.Kind.PRODUCT) line.setCatalogItemId(priced.itemId());
            else line.setPackageId(priced.itemId());
            line.setSku(priced.sku());
            line.setName(cut(priced.name(), 255));
            line.setImageUrl(priced.image());
            line.setBrand(cut(priced.brand(), 140));
            line.setCategory(cut(priced.category(), 140));
            line.setUnitsPerItem(priced.unitsPerItem());
            line.setQuantity(priced.quantity());
            line.setListUnitPrice(priced.listUnitPrice());
            line.setUnitPrice(priced.unitPrice());
            line.setLineTotal(priced.lineTotal());
            line.setContentsJson(contentsJson(priced));
            line.setAllocationId(priced.allocationId());
            line.setQuoteId(priced.quoteId());
            lines.add(line);
        }
        orderLines.saveAll(lines);
        // The allocation lines' units come off their allocations now, in this transaction and under the stock lock.
        Map<UUID, Integer> allocationUnits = new LinkedHashMap<>();
        cart.lines().stream().filter(l -> l.allocationId() != null)
                .forEach(l -> allocationUnits.merge(l.allocationId(), l.quantity(), Integer::sum));
        if (!allocationUnits.isEmpty()) allocations.recordOrdered(saved, allocationUnits, placedByName);
        orderUnits.saveAll(cart.units().stream()
                .map(u -> new DistributorOrderUnit(saved.getId(), u.itemCode(), cut(u.itemName(), 255), u.units(), u.rate()))
                .toList());
        orderEvents.save(new DistributorOrderEvent(saved.getId(), status, now, null, null));
        invoiceService.issueFor(saved, company, now);

        audit.success("DISTRIBUTOR_ORDER_PLACE", DistributorAudit.ORDER, saved.getId(), "order", saved.getNumber(),
                "status", status.api(), "method", checkout.method().api(), "total", saved.getTotal(),
                "approval", approval == null ? null : approval.getNumber());

        Set<String> to = notifier.fanOut(company.getId(),
                com.buyology.ecommerce.distributor.notification.DistributorNotifier.ORDER_PLACED,
                com.buyology.ecommerce.distributor.notification.DistributorNotifier.params("orderId", saved.getNumber(),
                        "total", saved.getTotal(), "currency", saved.getCurrency(), "status", status.api()),
                "/orders/" + saved.getNumber(),
                notifier.team(company.getId(), placedByMemberId, DistributorMember.Role.OWNER));
        mailer.orderPlaced(to, saved.getNumber(), status.api(), saved.getTotal(), saved.getCurrency(), checkout.method().api());
        mailer.staffOrderPlaced(company.getName(), saved.getNumber(), status.api(), saved.getTotal(), saved.getCurrency(),
                checkout.method().api());
        if (status == DistributorOrderStatus.PLACED) {
            erpSync.syncAfterCommit(saved.getId());
        }
        return saved;
    }

    // ── validation ───────────────────────────────────────────────────────────────

    /**
     * Checks the checkout fields the way the dashboard's {@code orderDraftProblem} does. A quote is
     * lenient: no PO, incoterm or payment method needed yet, and the delivery option defaults to standard.
     */
    public Validated validate(UUID companyId, CheckoutInput input, boolean forQuote, boolean checkDate) {
        if (input == null || input.lines() == null || input.lines().isEmpty()) {
            throw DistributorException.badRequest("no_items", "The order has no items");
        }
        if (input.lines().size() > DistributorPricingService.MAX_LINES) {
            throw DistributorException.badRequest("order_invalid", "Too many lines").with("field", "lines");
        }
        DeliveryOption delivery = DeliveryOption.fromApi(input.deliveryOption());
        if (delivery == null) {
            if (!forQuote || (input.deliveryOption() != null && !input.deliveryOption().isBlank())) {
                throw DistributorException.badRequest("order_invalid", "Choose a delivery option").with("field", "deliveryOption");
            }
            delivery = DeliveryOption.STANDARD;
        }
        Incoterm incoterm = Incoterm.fromApi(input.incoterm());
        if (incoterm == null && (!forQuote || (input.incoterm() != null && !input.incoterm().isBlank()))) {
            throw DistributorException.badRequest("order_invalid", "Choose an incoterm").with("field", "incoterm");
        }
        String po = input.purchaseOrder() == null ? null : input.purchaseOrder().trim();
        if (!forQuote && (po == null || po.isEmpty())) {
            throw DistributorException.badRequest("po_required", "A purchase order number is required");
        }
        if (po != null && po.length() > 40) {
            throw DistributorException.badRequest("order_invalid", "The PO number is 40 characters at most").with("field", "purchaseOrder");
        }
        String notes = input.notes() == null || input.notes().isBlank() ? null : input.notes().trim();
        if (notes != null && notes.length() > 500) {
            throw DistributorException.badRequest("order_invalid", "Notes are 500 characters at most").with("field", "notes");
        }
        DistributorWarehouse warehouse = null;
        if (!delivery.isCollection()) {
            if (input.shipTo() == null || input.shipTo().warehouseId() == null) {
                if (!forQuote) throw DistributorException.badRequest("ship_to_required", "Choose the warehouse to ship to");
            } else {
                warehouse = warehouses.findByIdAndCompanyIdAndDeletedAtIsNull(input.shipTo().warehouseId(), companyId)
                        .orElseThrow(() -> DistributorException.badRequest("warehouse_invalid", "That warehouse was not found"));
            }
        }
        LocalDate requested = null;
        if (input.requestedDeliveryDate() != null && !input.requestedDeliveryDate().isBlank()) {
            String value = input.requestedDeliveryDate().trim();
            if (checkDate) {
                String problem = CheckoutRules.requestedDateProblem(value, LocalDate.now(BusinessZone.ID));
                if (problem != null) {
                    throw DistributorException.badRequest("requested_date_" + problem, "Choose another delivery date");
                }
            }
            try {
                requested = LocalDate.parse(value);
            } catch (java.time.format.DateTimeParseException e) {
                throw DistributorException.badRequest("requested_date_invalid", "Choose another delivery date");
            }
        }
        DistributorPaymentMethod method = DistributorPaymentMethod.fromApi(input.paymentMethod());
        if (method == null && !forQuote) {
            throw DistributorException.badRequest("order_invalid", "Choose a payment method").with("field", "paymentMethod");
        }
        return new Validated(delivery, incoterm, method, warehouse, requested, po, notes,
                Boolean.TRUE.equals(input.allowPartialShipments()));
    }

    // ── views ────────────────────────────────────────────────────────────────────

    public static List<OrderLineView> lineViews(PricedCart cart) {
        return cart.lines().stream().map(line -> new OrderLineView(line.key(), line.kind().api(), line.itemId(), line.sku(),
                line.name(), line.image(), line.brand(), line.category(), null, line.unitsPerItem(), line.quantity(),
                line.listUnitPrice(), line.unitPrice(), line.lineTotal(),
                line.contents() == null ? null : line.contents().stream()
                        .map(c -> new ContentView(c.sku(), c.name(), c.quantity())).toList(),
                line.allocationNumber(), line.quoteNumber())).toList();
    }

    public static TotalsView totalsView(PricedCart cart) {
        return new TotalsView(cart.totals().subtotal(), cart.totals().shipping(), Money.fraction(cart.totals().vatRatePercent()),
                cart.totals().vat(), cart.totals().total());
    }

    private String contentsJson(PricedLine line) {
        if (line.contents() == null || line.contents().isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(line.contents().stream()
                    .map(c -> new ContentView(c.sku(), c.name(), c.quantity())).toList());
        } catch (Exception e) {
            return null;
        }
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
