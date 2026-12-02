package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ApprovalDecisionView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ApprovalView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.CustomerView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderDraftView;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipToView;
import com.buyology.ecommerce.distributor.order.domain.ApprovalStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorApprovalRequest;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.repository.DistributorApprovalRequestRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedCart;
import com.buyology.ecommerce.distributor.warehouse.DistributorWarehouse;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Approval requests: a buyer's checkout above their limit waits here for an Owner or Finance decision.
 * Approving re-prices and re-checks the checkout and places it as the buyer's order.
 */
@Service
public class DistributorApprovalService {

    private final DistributorApprovalRequestRepository requests;
    private final DistributorOrderRepository orders;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DistributorCheckoutService checkout;
    private final DistributorOrderViews orderViews;
    private final DocumentNumbers numbers;
    private final DistributorMailer mailer;
    private final DistributorAudit audit;
    private final ObjectMapper objectMapper;
    private final com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier;

    public DistributorApprovalService(DistributorApprovalRequestRepository requests, DistributorOrderRepository orders,
                                      DistributorCompanyRepository companies, CountryRepository countries,
                                      DistributorCheckoutService checkout,
                                      DistributorOrderViews orderViews, DocumentNumbers numbers, DistributorMailer mailer,
                                      DistributorAudit audit, ObjectMapper objectMapper,
                                      com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier) {
        this.notifier = notifier;
        this.requests = requests;
        this.orders = orders;
        this.companies = companies;
        this.countries = countries;
        this.checkout = checkout;
        this.orderViews = orderViews;
        this.numbers = numbers;
        this.mailer = mailer;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public ApprovalView submit(DistributorPrincipal principal, CheckoutInput input) {
        PricedCart cart = checkout.priceForRequest(principal, input);
        if (!CheckoutRules.needsApproval(principal.role(), principal.approvalLimit(), cart.totals().total())) {
            throw DistributorException.conflict("approval_not_needed", "This order is within your limit; place it directly");
        }
        DistributorCompany company = companies.findById(principal.companyId()).orElseThrow(DistributorException::notFound);
        DistributorCheckoutService.Validated validated = checkout.validate(principal.companyId(), input, false, true);
        DistributorApprovalRequest request = new DistributorApprovalRequest();
        request.setNumber(numbers.next(DocumentNumbers.APPROVAL));
        request.setCompanyId(principal.companyId());
        request.setRequestedByMemberId(principal.memberId());
        request.setRequestedByName(principal.name());
        request.setStatus(ApprovalStatus.PENDING);
        request.setApprovalLimit(principal.approvalLimit());
        request.setDraftJson(json(input));
        request.setQuoteJson(json(draftView(cart, validated, company)));
        request.setTotal(cart.totals().total());
        request.setCurrency(cart.currency());
        DistributorApprovalRequest saved = requests.save(request);
        audit.success("DISTRIBUTOR_APPROVAL_REQUEST", DistributorAudit.APPROVAL, saved.getId(), "request", saved.getNumber(),
                "total", saved.getTotal(), "limit", saved.getApprovalLimit());
        mailer.approvalRequested(notifier.fanOut(principal.companyId(),
                        com.buyology.ecommerce.distributor.notification.DistributorNotifier.APPROVAL_REQUESTED,
                        com.buyology.ecommerce.distributor.notification.DistributorNotifier.params("requestId", saved.getNumber(),
                                "requester", principal.name(), "total", saved.getTotal(), "currency", saved.getCurrency()),
                        "/approvals/" + saved.getNumber(),
                        notifier.team(principal.companyId(), (UUID) null, DistributorMember.Role.OWNER, DistributorMember.Role.FINANCE)),
                saved.getNumber(), principal.name(), saved.getTotal(), saved.getCurrency());
        return view(saved, null, null);
    }

    @Transactional(readOnly = true)
    public List<ApprovalView> list(DistributorPrincipal principal, String status, Boolean mine) {
        ApprovalStatus filter = ApprovalStatus.fromApi(status);
        if (status != null && !status.isBlank() && filter == null) throw DistributorException.invalid("status", "Unknown status");
        boolean approver = principal.can(DistributorAction.ORDERS_APPROVE);
        List<DistributorApprovalRequest> all = requests.findByCompanyIdOrderByCreatedAtDesc(principal.companyId(), PageRequest.of(0, 500));
        return views(all.stream()
                .filter(r -> (approver && !Boolean.TRUE.equals(mine)) || r.getRequestedByMemberId().equals(principal.memberId()))
                .filter(r -> filter == null || r.getStatus() == filter)
                .toList(), false);
    }

    @Transactional(readOnly = true)
    public ApprovalView get(DistributorPrincipal principal, String idOrNumber) {
        DistributorApprovalRequest request = find(principal.companyId(), idOrNumber);
        requireVisible(principal, request);
        return views(List.of(request), false).get(0);
    }

    @Transactional
    public ApprovalDecisionView approve(DistributorPrincipal approver, String idOrNumber) {
        DistributorApprovalRequest request = find(approver.companyId(), idOrNumber);
        if (request.getStatus() != ApprovalStatus.PENDING) {
            throw DistributorException.conflict("approval_decided", "This request was already decided");
        }
        CheckoutInput input = parse(request.getDraftJson());
        DistributorOrder order = checkout.placeApproved(request, input, approver);
        request.setStatus(ApprovalStatus.APPROVED);
        request.setDecidedAt(Instant.now());
        request.setDecidedByMemberId(approver.memberId());
        request.setDecidedByName(approver.name());
        request.setOrderId(order.getId());
        requests.save(request);
        audit.success("DISTRIBUTOR_APPROVAL_DECIDE", DistributorAudit.APPROVAL, request.getId(), "to", "approved",
                "order", order.getNumber());
        mailer.approvalDecided(requesterEmail(request, true, order.getNumber(), null), request.getNumber(), true,
                order.getNumber(), null);
        return new ApprovalDecisionView(view(request, order.getNumber(), null), orderViews.view(order));
    }

    @Transactional
    public ApprovalView reject(DistributorPrincipal approver, String idOrNumber, String reason) {
        if (reason == null || reason.isBlank()) throw DistributorException.badRequest("reason_required", "Give a reason");
        if (reason.trim().length() > 500) throw DistributorException.badRequest("reason_too_long", "The reason is 500 characters at most");
        DistributorApprovalRequest request = find(approver.companyId(), idOrNumber);
        if (request.getStatus() != ApprovalStatus.PENDING) {
            throw DistributorException.conflict("approval_decided", "This request was already decided");
        }
        request.setStatus(ApprovalStatus.REJECTED);
        request.setDecidedAt(Instant.now());
        request.setDecidedByMemberId(approver.memberId());
        request.setDecidedByName(approver.name());
        request.setRejectionReason(reason.trim());
        requests.save(request);
        audit.success("DISTRIBUTOR_APPROVAL_DECIDE", DistributorAudit.APPROVAL, request.getId(), "to", "rejected");
        mailer.approvalDecided(requesterEmail(request, false, null, reason.trim()), request.getNumber(), false, null,
                reason.trim());
        return view(request, null, null);
    }

    @Transactional(readOnly = true)
    public List<ApprovalView> adminList(UUID companyId, String status) {
        ApprovalStatus filter = ApprovalStatus.fromApi(status);
        if (status != null && !status.isBlank() && filter == null) throw DistributorException.invalid("status", "Unknown status");
        return views(requests.findForAdmin(companyId, filter, PageRequest.of(0, 500)), true);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private void requireVisible(DistributorPrincipal principal, DistributorApprovalRequest request) {
        if (!principal.can(DistributorAction.ORDERS_APPROVE) && !request.getRequestedByMemberId().equals(principal.memberId())) {
            throw DistributorException.forbidden();
        }
    }

    private DistributorApprovalRequest find(UUID companyId, String idOrNumber) {
        UUID uuid = DistributorOrderService.parseUuid(idOrNumber);
        return (uuid != null ? requests.findByIdAndCompanyId(uuid, companyId)
                : requests.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    /** The requester's feed entry for the decision, and their address when they keep that email. */
    private java.util.Set<String> requesterEmail(DistributorApprovalRequest request, boolean approved, String orderNumber,
                                                 String reason) {
        return notifier.fanOut(request.getCompanyId(), approved
                        ? com.buyology.ecommerce.distributor.notification.DistributorNotifier.APPROVAL_APPROVED
                        : com.buyology.ecommerce.distributor.notification.DistributorNotifier.APPROVAL_REJECTED,
                com.buyology.ecommerce.distributor.notification.DistributorNotifier.params("requestId", request.getNumber(),
                        "orderId", orderNumber, "reason", reason),
                "/approvals/" + request.getNumber(),
                notifier.team(request.getCompanyId(), request.getRequestedByMemberId()));
    }

    private OrderDraftView draftView(PricedCart cart, DistributorCheckoutService.Validated validated, DistributorCompany company) {
        DistributorWarehouse warehouse = validated.warehouse();
        ShipToView shipTo = warehouse == null ? null : new ShipToView(warehouse.getId(), warehouse.getName(), warehouse.getCode(),
                warehouse.getContactName(), warehouse.getContactPhone(), warehouse.getReceivingHours());
        AddressView shipping = warehouse == null ? null : new AddressView(warehouse.getAddressLine1(), warehouse.getAddressLine2(),
                warehouse.getCity(), warehouse.getRegion(), warehouse.getPostalCode(), warehouse.getCountry());
        return new OrderDraftView(DistributorCheckoutService.lineViews(cart), DistributorCheckoutService.totalsView(cart),
                validated.delivery().api(), validated.purchaseOrder(), validated.notes(),
                validated.incoterm() == null ? null : validated.incoterm().name(), shipTo,
                validated.requestedDate() == null ? null : validated.requestedDate().toString(),
                validated.allowPartialShipments(), validated.method() == null ? null : validated.method().api(),
                new CustomerView(company.getName(), company.getContactName(), company.getContactEmail(), company.getContactPhone(),
                        company.getTaxId()),
                new AddressView(company.getAddressLine1(), company.getAddressLine2(), company.getAddressCity(),
                        company.getAddressRegion(), company.getAddressPostalCode(), company.getAddressCountry()),
                shipping);
    }

    private List<ApprovalView> views(List<DistributorApprovalRequest> list, boolean withCompany) {
        if (list.isEmpty()) return List.of();
        Map<UUID, String> orderNumbers = orders.findByIdIn(list.stream().map(DistributorApprovalRequest::getOrderId)
                        .filter(Objects::nonNull).toList()).stream()
                .collect(Collectors.toMap(DistributorOrder::getId, DistributorOrder::getNumber));
        Map<UUID, CompanyRef> companyRefs = Map.of();
        if (withCompany) {
            Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorApprovalRequest::getCompanyId)
                    .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
            Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId).distinct().toList())
                    .stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
            companyRefs = byId.values().stream().collect(Collectors.toMap(DistributorCompany::getId,
                    c -> new CompanyRef(c.getId(), c.getName(), codes.get(c.getCountryId()))));
        }
        Map<UUID, CompanyRef> refs = companyRefs;
        return list.stream().map(r -> view(r, r.getOrderId() == null ? null : orderNumbers.get(r.getOrderId()),
                refs.get(r.getCompanyId()))).toList();
    }

    private ApprovalView view(DistributorApprovalRequest request, String orderNumber, CompanyRef company) {
        OrderDraftView draft;
        try {
            draft = objectMapper.readValue(request.getQuoteJson(), OrderDraftView.class);
        } catch (JsonProcessingException e) {
            draft = null;
        }
        return new ApprovalView(request.getNumber(), request.getId(), request.getCreatedAt(), request.getStatus().api(),
                new PersonRef(request.getRequestedByMemberId(), request.getRequestedByName()), request.getApprovalLimit(), draft,
                request.getDecidedAt(), request.getDecidedByMemberId() == null ? null
                : new PersonRef(request.getDecidedByMemberId(), request.getDecidedByName()),
                request.getRejectionReason(), orderNumber, company);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not store the approval request", e);
        }
    }

    private CheckoutInput parse(String json) {
        try {
            return objectMapper.readValue(json, CheckoutInput.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The stored checkout of this request cannot be read", e);
        }
    }
}
