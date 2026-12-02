package com.buyology.ecommerce.order.controller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.buyology.ecommerce.order.dto.BuyNowOrderRequest;
import com.buyology.ecommerce.order.dto.CreateOrderRequest;
import com.buyology.ecommerce.order.dto.OrderResponse;
import com.buyology.ecommerce.order.dto.OrderSummaryResponse;
import com.buyology.ecommerce.membership.service.B2bCreditOrderService;
import com.buyology.ecommerce.order.service.OrderService;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * Customer-facing order endpoints.
 * All endpoints require an authenticated user; ownership is enforced in the service layer.
 */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    /** Hard cap on page size for order listings to prevent unbounded queries (DoS). */
    private static final int MAX_PAGE_SIZE = 100;

    private final OrderService orderService;
    private final B2bCreditOrderService b2bCreditOrderService;
    private final AuthCredentialRepository authCredentialRepository;
    private final com.buyology.ecommerce.order.service.CashOnDeliveryPolicy cashOnDeliveryPolicy;
    private final com.buyology.ecommerce.cart.service.CartConflictRetry conflictRetry;

    public OrderController(OrderService orderService,
                           B2bCreditOrderService b2bCreditOrderService,
                           AuthCredentialRepository authCredentialRepository,
                           com.buyology.ecommerce.order.service.CashOnDeliveryPolicy cashOnDeliveryPolicy,
                           com.buyology.ecommerce.cart.service.CartConflictRetry conflictRetry) {
        this.cashOnDeliveryPolicy = cashOnDeliveryPolicy;
        this.conflictRetry = conflictRetry;
        this.orderService = orderService;
        this.b2bCreditOrderService = b2bCreditOrderService;
        this.authCredentialRepository = authCredentialRepository;
    }

    /**
     * Create a new order from a checked-out cart.
     * The caller must own the cart and the delivery address.
     * The order starts in PENDING_PAYMENT until the payment webhook confirms success.
     */
    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrderResponse>> createOrder(
            @AuthenticationPrincipal UUID userId,
            @RequestHeader("X-Auth-Credential-Id") UUID authCredentialId,
            @Valid @RequestBody CreateOrderRequest request) {
        // The authCredentialId is client-supplied — verify it actually belongs to the
        // authenticated user so one user cannot place orders under another's credential.
        requireOwnedCredential(userId, authCredentialId);
        return ApiResponse.created(
                conflictRetry.run(() -> orderService.createOrder(userId, authCredentialId, request)),
                "Order created successfully");
    }

    /**
     * Create a "Buy Now" order for a single product, bypassing the user's cart.
     * The user's persistent cart is left untouched; an ephemeral one-item cart is
     * used internally. Starts in PENDING_PAYMENT like any other order.
     */
    @GetMapping("/delivery-quote")
    public ResponseEntity<ApiResponse<com.buyology.ecommerce.order.dto.DeliveryQuoteResponse>> deliveryQuote(
            @RequestParam java.math.BigDecimal subtotal,
            @RequestParam String currency,
            @RequestParam(required = false) String country) {
        return ApiResponse.success(
                orderService.quoteDeliveryFees(subtotal, currency, country),
                "Delivery quote");
    }

    /**
     * Whether this checkout may be settled in cash at handover, and why not when it may not.
     *
     * <p>The storefront cannot work this out for itself — the switch, the market list and the
     * ceiling are all server-side configuration — and it must not offer an option the order
     * pipeline will refuse, because the customer would choose cash and be told no at the last
     * step. Same policy object the pipeline enforces, so the two cannot disagree.
     *
     * <p>Authenticated like the rest of {@code /api/orders/**} (and like the delivery quote beside
     * it), which costs nothing here — only a signed-in shopper reaches the checkout page.
     */
    @GetMapping("/cash-on-delivery")
    public ResponseEntity<ApiResponse<CashOnDeliveryAvailability>> cashOnDeliveryAvailability(
            @RequestParam(required = false) String country,
            @RequestParam(required = false) java.math.BigDecimal total,
            @RequestParam(required = false) String currency) {
        String reason = cashOnDeliveryPolicy.rejectionReason(country, total, currency);
        return ApiResponse.success(
                new CashOnDeliveryAvailability(
                        reason == null,
                        cashOnDeliveryPolicy.isEnabled(),
                        reason,
                        cashOnDeliveryPolicy.maxOrderTotalAed()),
                "Cash on delivery availability");
    }

    /**
     * @param available        whether this exact checkout may choose cash
     * @param offered          whether cash is offered by this platform AT ALL, regardless of this
     *                         order. The difference is what a page needs to decide between staying
     *                         silent and explaining itself: when cash is switched off nobody wants to
     *                         be told about a method they have never seen, but when it is on and THIS
     *                         order does not qualify, saying nothing reads as the site being broken.
     *                         The storefront previously inferred this from whether a ceiling existed,
     *                         which is wrong — with no ceiling configured (the default) it concluded
     *                         "switched off" for every refusal and explained nothing, ever.
     * @param reason           the customer-facing explanation when it may not; null when it may
     * @param maxOrderTotalAed the single-order ceiling in AED, or null when there is none — so the
     *                         page can say "cash up to X" before a basket even has a total
     */
    public record CashOnDeliveryAvailability(boolean available, boolean offered, String reason,
                                             java.math.BigDecimal maxOrderTotalAed) {}

    @PostMapping("/buy-now")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrderResponse>> createBuyNowOrder(
            @AuthenticationPrincipal UUID userId,
            @RequestHeader("X-Auth-Credential-Id") UUID authCredentialId,
            @Valid @RequestBody BuyNowOrderRequest request) {
        requireOwnedCredential(userId, authCredentialId);
        return ApiResponse.created(
                conflictRetry.run(() -> orderService.createBuyNowOrder(userId, authCredentialId, request)),
                "Order created successfully");
    }

    /**
     * Resolves the client-supplied authCredentialId to its owning userId and asserts
     * it matches the authenticated principal (admins bypass). Throws 403 otherwise.
     */
    private void requireOwnedCredential(UUID userId, UUID authCredentialId) {
        UUID ownerUserId = authCredentialRepository.findById(authCredentialId)
                .map(c -> c.getUserId())
                .orElse(null);
        SecurityUtils.requireSelfOrAdmin(ownerUserId);
    }

    /**
     * Get a single order by ID. Returns 404 if the order does not belong to the caller.
     */
    @GetMapping("/{orderId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrder(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID orderId) {
        return ApiResponse.success(
                orderService.getOrderForCustomer(orderId, userId),
                "Order fetched successfully");
    }

    /**
     * List all orders for the authenticated customer (most recent first).
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Page<OrderSummaryResponse>>> listMyOrders(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        // Clamp the page size to a sane maximum to prevent unbounded result sets (DoS).
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return ApiResponse.success(
                orderService.listCustomerOrders(userId, page, safeSize),
                "Orders fetched successfully");
    }

    /**
     * Cancel an order placed by the authenticated customer.
     */
    /**
     * Apply B2B credit to a pending order.
     *
     * Body: {@code { "amount": optional decimal in wallet currency }}.
     * If {@code amount} is null/omitted, applies the full order total (capped at the wallet balance).
     * Otherwise applies that amount (capped at order total + wallet balance), and the order
     * remains in PENDING_PAYMENT for the remainder, which the frontend then settles via Paymob.
     */
    public record PayWithCreditRequest(java.math.BigDecimal amount) {}

    @PostMapping("/{orderId}/pay-with-credit")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> payWithCredit(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID orderId,
            @RequestBody(required = false) PayWithCreditRequest body) {
        return b2bCreditOrderService.payOrderWithCredit(
                userId, orderId, body == null ? null : body.amount());
    }

    @PostMapping("/{orderId}/cancel")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<OrderResponse>> cancelOrder(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID orderId,
            @RequestBody(required = false) CancelOrderRequest request) {
        String reason = request != null ? request.reason() : null;
        JsonNode feedback = request != null ? request.feedback() : null;
        return ApiResponse.success(
                orderService.customerCancelOrder(orderId, userId, reason, feedback),
                "Order cancelled successfully");
    }

    /**
     * Body of a customer cancellation. Both components are optional and an absent body is still a
     * valid cancellation, as it always was.
     *
     * <p>{@code reason} is unchanged: readable English prose, capped at 1000 chars, which becomes the
     * order's cancellation reason and the note on its CANCELLED tracking event — so it is shown back
     * to the customer and read by admins.
     *
     * <p>{@code feedback} is the same cancellation reason as structured answers, for counting rather
     * than reading. It is absent for an admin cancellation and for any client that has not shipped the
     * questionnaire yet, and absent must behave exactly as before.
     *
     * <p>It is taken as a raw {@link JsonNode} rather than bound to a record, which is the one
     * deliberate piece of laxness on this endpoint. Binding it to a type made Jackson the first gate,
     * and Jackson's answer to a shape it dislikes is to fail the whole request: {@code
     * "submittedAt":"29/09/2026"} or {@code "answers":"none"} raised a binding error before the
     * controller ran, Spring returned HTTP 400, and the shopper could not cancel their order at all.
     * Strictness here buys nothing — {@code CancellationFeedbackCodec} does not trust a single value
     * in this object regardless, and rebuilds the stored document from cleaned and capped ones — so
     * the only thing type-checking could add is a new way for the analytics to take the cancellation
     * down with it. The codec treats an unusable node exactly as it treats an unusable value: it
     * stores nothing and the cancellation proceeds.
     *
     * <p>Unknown keys are ignored at this level too. The app-wide {@code ObjectMapper} keeps Jackson's
     * default {@code FAIL_ON_UNKNOWN_PROPERTIES}, so a client posting one stray key here — the id it
     * already put in the path, a client version, a telemetry field — got an HTTP 400 and could not
     * cancel the order. There is no key on this body whose silent ignoring can lose anything: both
     * real components are optional, and an empty body has always been a valid cancellation. Refusing
     * the request cannot be the cheaper mistake.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CancelOrderRequest(String reason, JsonNode feedback) {}
}
