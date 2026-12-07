package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.order.event.PaymentSucceededEvent;
import com.buyology.ecommerce.order.event.PaymentFailedEvent;
import com.buyology.ecommerce.payment.domain.*;
import com.buyology.ecommerce.payment.dto.*;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.enums.PaymentPurpose;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.enums.RefundStatus;
import com.buyology.ecommerce.payment.event.CourierFeePaidEvent;
import com.buyology.ecommerce.payment.event.RepairCourierFeePaidEvent;
import com.buyology.ecommerce.payment.event.SellCourierFeePaidEvent;
import com.buyology.ecommerce.payment.repository.*;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.user.domain.UserAddress;
import com.buyology.ecommerce.user.repository.UserAddressRepository;
import com.buyology.ecommerce.user.service.UserProfileService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private static final String COULD_NOT_ASK_PAYMOB = "Paymob could not be asked to confirm this payment";
    private static final String PAYMOB_HAS_NOT_CONFIRMED = "Paymob does not confirm this payment yet";
    /** What the audit row says of a signed success that is waiting rather than refused. */
    private static final List<String> AWAITING_PAYMOB = List.of(COULD_NOT_ASK_PAYMOB, PAYMOB_HAS_NOT_CONFIRMED);
    /** How long one of those rows holds back a new charge. The sweep has had a day of tries by then. */
    private static final java.time.Duration AWAITING_PAYMOB_HOLD = java.time.Duration.ofHours(24);

    private final PaymentProviderRepository providerRepo;
    private final PaymentMethodConfigRepository methodConfigRepo;
    private final PaymentTransactionRepository transactionRepo;
    private final PaymentWebhookEventRepository webhookEventRepo;
    private final ProcessedWebhookEventRepository processedWebhookEventRepo;
    private final PaymentRefundRepository refundRepo;
    private final RefundClaimStore refundClaimStore;
    private final PaymobClient paymobClient;

    /**
     * For locking and re-reading one payment row before settling it. Field-injected so the
     * constructor keeps its shape.
     */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final UserProfileService userProfileService;
    private final UserAddressRepository addressRepo;
    private final ApplicationEventPublisher eventPublisher;
    private final CurrencyExchangeService currencyExchangeService;
    private final com.buyology.ecommerce.payment.config.PaymobProperties paymobProperties;
    private final org.springframework.beans.factory.ObjectProvider<com.buyology.ecommerce.membership.service.CreditPaybackService> creditPaybackProvider;
    private final org.springframework.beans.factory.ObjectProvider<com.buyology.ecommerce.order.repository.OrderRepository> orderRepoProvider;
    private final com.buyology.ecommerce.auth.repository.AuthCredentialRepository authCredentialRepo;
    private final com.buyology.ecommerce.user.service.AccountStatusValidator accountStatusValidator;
    private final PaymentRedirectPolicy redirectPolicy;
    private final PaymentAnomalyService anomalyService;
    private final com.buyology.ecommerce.membership.repository.CreditPaybackAttemptRepository paybackAttemptRepo;
    private final com.buyology.ecommerce.cart.repository.CartRepository cartRepository;
    /** See {@code payments.cart-first-enabled} in application-prod.properties. */
    private final boolean cartFirstEnabled;

    /** The activity history; absent in narrow test contexts, where nothing is recorded. */
    private com.buyology.ecommerce.activity.service.ActivityService activity;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setActivityService(com.buyology.ecommerce.activity.service.ActivityService activity) {
        this.activity = activity;
    }

    public PaymentService(
            RefundClaimStore refundClaimStore,
            PaymentProviderRepository providerRepo,
            PaymentMethodConfigRepository methodConfigRepo,
            PaymentTransactionRepository transactionRepo,
            PaymentWebhookEventRepository webhookEventRepo,
            ProcessedWebhookEventRepository processedWebhookEventRepo,
            PaymentRefundRepository refundRepo,
            PaymobClient paymobClient,
            ObjectMapper objectMapper,
            UserProfileService userProfileService,
            UserAddressRepository addressRepo,
            ApplicationEventPublisher eventPublisher,
            CurrencyExchangeService currencyExchangeService,
            com.buyology.ecommerce.payment.config.PaymobProperties paymobProperties,
            org.springframework.beans.factory.ObjectProvider<com.buyology.ecommerce.membership.service.CreditPaybackService> creditPaybackProvider,
            org.springframework.beans.factory.ObjectProvider<com.buyology.ecommerce.order.repository.OrderRepository> orderRepoProvider,
            com.buyology.ecommerce.auth.repository.AuthCredentialRepository authCredentialRepo,
            com.buyology.ecommerce.user.service.AccountStatusValidator accountStatusValidator,
            PaymentRedirectPolicy redirectPolicy,
            PaymentAnomalyService anomalyService,
            com.buyology.ecommerce.membership.repository.CreditPaybackAttemptRepository paybackAttemptRepo,
            com.buyology.ecommerce.cart.repository.CartRepository cartRepository,
            @org.springframework.beans.factory.annotation.Value(
                    "${payments.cart-first-enabled:true}") boolean cartFirstEnabled) {
        this.providerRepo = providerRepo;
        this.methodConfigRepo = methodConfigRepo;
        this.transactionRepo = transactionRepo;
        this.webhookEventRepo = webhookEventRepo;
        this.processedWebhookEventRepo = processedWebhookEventRepo;
        this.refundRepo = refundRepo;
        this.refundClaimStore = refundClaimStore;
        this.paymobClient = paymobClient;
        this.objectMapper = objectMapper;
        this.userProfileService = userProfileService;
        this.addressRepo = addressRepo;
        this.eventPublisher = eventPublisher;
        this.currencyExchangeService = currencyExchangeService;
        this.paymobProperties = paymobProperties;
        this.creditPaybackProvider = creditPaybackProvider;
        this.orderRepoProvider = orderRepoProvider;
        this.authCredentialRepo = authCredentialRepo;
        this.accountStatusValidator = accountStatusValidator;
        this.redirectPolicy = redirectPolicy;
        this.anomalyService = anomalyService;
        this.paybackAttemptRepo = paybackAttemptRepo;
        this.cartRepository = cartRepository;
        this.cartFirstEnabled = cartFirstEnabled;
    }

    /**
     * Resolves the {@code users.id} that owns a given {@code auth_credentials.id} and
     * asserts it is the authenticated principal (admins bypass). {@code customerId}
     * stored on transactions is an auth_credentials.id, whereas the JWT principal is a
     * users.id — this bridges the two for ownership checks.
     */
    private void requireOwnsByCredentialId(UUID authCredentialId) {
        if (authCredentialId == null) {
            throw new org.springframework.security.access.AccessDeniedException("Not allowed");
        }
        UUID ownerUserId = authCredentialRepo.findById(authCredentialId)
                .map(c -> c.getUserId())
                .orElseThrow(() -> new org.springframework.security.access.AccessDeniedException("Not allowed"));
        SecurityUtils.requireSelfOrAdmin(ownerUserId);
    }

    // =========================================================================
    // Initiate payment — Paymob Intention API (v2, single-call flow)
    // =========================================================================

    @Transactional(readOnly = true)
    public AvailablePaymentMethodsResponse availablePaymentMethods() {
        PaymentProvider provider = providerRepo.findFirstByIsActiveTrue().orElse(null);
        if (provider == null || provider.getSecretKey() == null || provider.getSecretKey().isBlank()
                || provider.getPublicKey() == null || provider.getPublicKey().isBlank()
                || provider.getHmacSecret() == null || provider.getHmacSecret().isBlank()
                || provider.getBaseUrl() == null || provider.getBaseUrl().isBlank()) {
            return new AvailablePaymentMethodsResponse(List.of(), "AED");
        }
        List<PaymentMethodType> methods = List.of(PaymentMethodType.CARD, PaymentMethodType.TABBY, PaymentMethodType.TAMARA)
                .stream().filter(method -> methodConfigRepo.findByProviderAndMethodTypeAndIsActiveTrue(provider, method)
                        .filter(this::usableCheckoutConfig)
                        .isPresent()).toList();
        return new AvailablePaymentMethodsResponse(methods, "AED");
    }

    private boolean usableCheckoutConfig(PaymentMethodConfig config) {
        try {
            return "AED".equalsIgnoreCase(config.getCurrency())
                    && config.getIntegrationId() != null
                    && config.getIntegrationId().matches("[0-9]+")
                    && Integer.parseInt(config.getIntegrationId()) > 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    public PaymentQuoteResponse quotePayment(BigDecimal amount, String currency) {
        if (amount == null || amount.signum() < 0 || amount.compareTo(new BigDecimal("100000000")) > 0
                || currency == null || currency.isBlank()) {
            throw new IllegalArgumentException("A valid amount and currency are required");
        }
        String from = currency.trim().toUpperCase(java.util.Locale.ROOT);
        java.util.Currency.getInstance(from); // Reject unsupported codes before reaching the FX provider.
        return new PaymentQuoteResponse(currencyExchangeService.convert(amount, from, "AED"), "AED");
    }

    @Transactional
    public PaymentInitiatedResponse initiatePayment(InitiatePaymentRequest req) {
        // The authenticated principal IS the users.id (JwtAuthenticationFilter sets it to
        // credentials.getUserId()). checkPaymentReadiness / findUser look up by users.id, so
        // we must pass currentUserId here — NOT req.getCustomerId(), which is an
        // auth_credentials.id and would throw "User not found" (the cause of the opaque 500
        // on mobile, which sends its auth_credentials.id as customerId).
        UUID currentUserId = SecurityUtils.currentUserId();
        // Block payment for accounts pending deletion — they must recover their account first
        // (also prevents charging the cart-first flow before its order is created on success).
        accountStatusValidator.requireActiveAccount(currentUserId);
        if (req.getAppOrderId() == null) {
            admitCartFirst(req);
        }
        // Store-pickup orders need no delivery address; only enforce the address
        // requirement for deliver-to-me orders (the order-first flow — mobile — has
        // the order here, so its delivery method tells us which). The cart-first flow
        // (no appOrderId yet) keeps the address requirement.
        boolean requireAddress = true;
        if (req.getAppOrderId() != null) {
            var preOrder = orderRepoProvider.getObject().findById(req.getAppOrderId())
                    .orElseThrow(() -> new IllegalArgumentException("Order not found. Please check your orders before paying again."));
            // A cash order must not also be chargeable online. repayOrder has always refused this,
            // with a comment about double-charging, but this entry point did not — so a direct call
            // could take the card payment while a courier was still on the way to collect the same
            // money in cash. The storefront happens to return before reaching here, which is not a
            // guarantee: the guard belongs on the endpoint, not on the one client that behaves.
            if (preOrder != null && preOrder.isCashOnDelivery()) {
                throw new IllegalStateException(
                        "This order is being paid in cash on delivery and cannot be paid online.");
            }
            if (preOrder != null
                    && preOrder.getDeliveryMethod() == com.buyology.ecommerce.order.domain.enums.DeliveryMethod.PICKUP) {
                requireAddress = false;
            }
        }
        userProfileService.checkPaymentReadiness(currentUserId, requireAddress);

        PaymentProvider provider = providerRepo.findFirstByIsActiveTrue()
                .orElseThrow(() -> new IllegalStateException("No active payment provider configured"));

        PaymentMethodConfig config = methodConfigRepo
                .findByProviderAndMethodTypeAndIsActiveTrue(provider, req.getMethodType())
                .orElseThrow(() -> new IllegalStateException(
                        "No active config for method: " + req.getMethodType()));

        String targetCurrency = "AED";

        // If the order has already had B2B credit applied, charge only the remainder.
        BigDecimal effectiveAmount = req.getAmount();
        if (req.getAppOrderId() != null) {
            var order = orderRepoProvider.getObject().findById(req.getAppOrderId()).orElse(null);
            // Server-side ownership + amount reconciliation: the client cannot pay for
            // someone else's order, nor pay less than the order's authoritative total.
            if (order != null) {
                if (order.getUserId() != null && !order.getUserId().equals(currentUserId)
                        && !SecurityUtils.isAdmin()) {
                    throw new org.springframework.security.access.AccessDeniedException(
                            "You are not allowed to pay for this order");
                }
                // Bind the stored transaction to the order's authoritative auth_credentials.id
                // so ownership reads (requireOwnsByCredentialId) resolve correctly regardless
                // of the customerId the client supplied. checkPaymentReadiness above already
                // validated the client value against the principal; this only corrects what we
                // persist, so a client sending its users.id can no longer 403 itself on read.
                if (order.getAuthCredentialId() != null) {
                    req.setCustomerId(order.getAuthCredentialId());
                }
                // An order is payable exactly once. Without this, POSTing /initiate again on an
                // order that is already paid opened a SECOND full-price charge: the customer was
                // debited twice, and the second capture settled a transaction nothing reconciles
                // against an order that was already settled, so it was never refunded either.
                if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
                    throw new IllegalStateException(
                            "Order " + order.getId() + " is " + order.getStatus()
                            + " and cannot be paid again.");
                }

                // PENDING_PAYMENT is not the same as unpaid. An underpayment leaves the order
                // PENDING_PAYMENT with a SUCCESS transaction against it, and a lost success event
                // does the same until reconcileStuckPayments catches up — in both cases money has
                // already been captured for this order, and charging again would take the FULL
                // amount a second time. REFUNDED is deliberately absent from the list: money given
                // back leaves the order legitimately payable.
                transactionRepo.findFirstByAppOrderIdAndStatusIn(order.getId(),
                                List.of(PaymentStatus.SUCCESS, PaymentStatus.PARTIALLY_REFUNDED))
                        .ifPresent(settled -> {
                            throw new IllegalStateException("Order " + order.getId()
                                    + " already has a settled payment (" + settled.getId()
                                    + "). It cannot be charged again — contact support.");
                        });

                // The other way to be paid and look unpaid: a signed success waits for Paymob's own
                // word now, so while Paymob's read API is failing the attempt stays PENDING and the
                // order keeps offering Pay Again, with the sweep twenty minutes away. A new charge here
                // would take the full amount a second time. Not for ever, though: after a day this is
                // a person's problem, and a customer whose payment really failed must be able to pay.
                if (webhookEventRepo.existsSuccessAwaitingConfirmation(order.getId(),
                        List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING), AWAITING_PAYMOB,
                        Instant.now().minus(AWAITING_PAYMOB_HOLD))) {
                    throw new IllegalStateException("We are still confirming your last payment for this "
                            + "order. Please check back in a few minutes.");
                }

                // The order's own currency, whatever the client named. Taking the client's meant the
                // total was converted out to a unit of its choosing and back again, rounded both ways,
                // and in a high-value unit that rounding is real money. Replaced rather than refused,
                // like the amount below: both clients send the order's currency, so a mismatch is
                // never a customer who needs an error.
                if (order.getCurrency() != null && !order.getCurrency().equalsIgnoreCase(req.getCurrency())) {
                    log.warn("[PAYMENT] Order {}: client named {} but the order is in {}. Using the order's.",
                            order.getId(), req.getCurrency(), order.getCurrency());
                    req.setCurrency(order.getCurrency());
                }
                BigDecimal orderTotal = order.getTotalAmount() == null ? BigDecimal.ZERO : order.getTotalAmount();

                // The order's total is what gets charged — not the client's number.
                //
                // This used to take req.getAmount() and merely check it against a 1% tolerance,
                // "for rounding / FX drift". Rounding error is ABSOLUTE — a fraction of a currency
                // unit — so a proportional band is the wrong shape for it, and FX drift does not
                // exist at all when the client pays in the order's own currency. What the band
                // actually bought was a discount: any shopper could pay 99% of any order and the
                // order completed normally, so the loss scaled with the basket — five dirhams on a
                // 500 AED order, a hundred and fifty on a 15,000 AED one, repeatable.
                //
                // Nothing about the client's figure is worth keeping, so it is replaced rather than
                // validated. A mismatch is still logged, because a client that computes a different
                // total is usually a storefront bug worth seeing (it is how the express delivery fee
                // discrepancy would have surfaced).
                if (req.getAmount() != null
                        && req.getAmount().subtract(orderTotal).abs().compareTo(new BigDecimal("0.01")) > 0) {
                    log.warn("[PAYMENT] Order {}: client asked to pay {} {} but the order total is {} {}. "
                                    + "Charging the order total.",
                            order.getId(), req.getAmount(), req.getCurrency(), orderTotal, req.getCurrency());
                }
                effectiveAmount = orderTotal;
            }
            if (order != null && order.getCreditApplied() != null
                    && order.getCreditApplied().compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal creditInRequestCcy = order.getCreditCurrency() != null
                        && order.getCreditCurrency().equalsIgnoreCase(req.getCurrency())
                        ? order.getCreditApplied()
                        : currencyExchangeService.convert(order.getCreditApplied(),
                                order.getCreditCurrency(), req.getCurrency());
                effectiveAmount = effectiveAmount
                        .subtract(creditInRequestCcy)
                        .max(BigDecimal.ZERO)
                        .setScale(2, java.math.RoundingMode.HALF_UP);
                if (effectiveAmount.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new IllegalStateException(
                            "Order is already fully settled by B2B credit; nothing to charge");
                }
                log.info("[PAYMENT] Credit-applied order {}: charging {} {} (was {} {} before credit of {} {})",
                        req.getAppOrderId(), effectiveAmount, req.getCurrency(),
                        req.getAmount(), req.getCurrency(),
                        order.getCreditApplied(), order.getCreditCurrency());
            }
        }

        BigDecimal convertedAmount = currencyExchangeService.convert(effectiveAmount, req.getCurrency(), targetCurrency);

        long amountCents = convertedAmount
                .multiply(BigDecimal.valueOf(100))
                .setScale(0, java.math.RoundingMode.HALF_UP)
                .longValueExact();

        UserAddress address = req.getAddressId() != null
                ? addressRepo.findById(req.getAddressId()).orElse(null)
                : null;
        // It goes onto the hosted page as billing data, and on the cart-first branch into the metadata
        // the order is later built from. Admins may pay a customer's order, so they may name its address.
        if (address != null && !SecurityUtils.isAdmin()
                && (address.getUser() == null || !currentUserId.equals(address.getUser().getId()))) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Address does not belong to the authenticated user");
        }
        // The ORDER is the last-resort source for billing data, and in practice the usual one:
        // storefront clients send appOrderId without addressId, and Paymob's hosted page then
        // showed "NA" for street/city/apartment on every checkout even though the order carried
        // the customer's full address all along. Same entity in the same transaction, so this is
        // an identity-map hit rather than a second query.
        var billingOrder = req.getAppOrderId() != null
                ? orderRepoProvider.getObject().findById(req.getAppOrderId()).orElse(null)
                : null;
        // One resolution for both blocks below. Paymob validates this field, and "NA" — the
        // placeholder every other billing field safely degrades to — is not a valid address, so an
        // absent email does not blank a line on the hosted page, it fails the whole intention.
        String payerEmail = firstNonBlank(
                req.getCustomerEmail(),
                billingOrder != null ? accountEmailFor(billingOrder.getUserId()) : null);

        if (req.getCustomerPhone() == null || req.getCustomerPhone().isBlank()) {
            var profile = userProfileService.getProfile(currentUserId);
            req.setCustomerPhone(firstNonBlank(address == null ? null : address.getPhoneNumber(),
                    billingOrder == null ? null : billingOrder.getRecipientPhone(),
                    profile == null ? null : profile.getPhoneNumber()));
        }
        // The same resolved contact is sent to Paymob and retained on the payment attempt,
        // so the dashboard can display it even when the original request omitted it.
        ObjectNode billingData = buildBillingData(req, address, billingOrder, payerEmail);

        ObjectNode customer = objectMapper.createObjectNode();
        customer.put("email", coalesce(payerEmail, "NA"));
        String[] nameParts = req.getBillingName() != null
                ? req.getBillingName().split(" ", 2)
                : new String[]{"NA", "NA"};
        customer.put("first_name", nameParts[0]);
        customer.put("last_name", nameParts.length > 1 ? nameParts[1] : "NA");
        if (req.getCustomerPhone() != null) {
            customer.put("phone_number", req.getCustomerPhone());
        }

        ArrayNode items = objectMapper.createArrayNode();
        ObjectNode item = objectMapper.createObjectNode();
        item.put("name", "Order " + (req.getAppOrderId() != null ? req.getAppOrderId() : "from cart"));
        item.put("amount", amountCents);
        item.put("description", "Payment for order");
        item.put("quantity", 1);
        items.add(item);

        int integrationId = Integer.parseInt(config.getIntegrationId());
        
        // 1. Save pending transaction first to get a UUID for merchant_order_id
        PaymentTransaction tx = savePendingTransaction(req, provider, config, convertedAmount, amountCents, targetCurrency);

        String redirectionUrl = redirectPolicy.resolve(req.getRedirectionUrl());

        // 2. Call Paymob API using tx.id as merchant_order_id. Any failure here (HTTP error,
        // malformed response, parse NPE, …) is converted to a PaymentGatewayException so the
        // client gets a clear 502 message instead of the opaque "An unexpected error occurred".
        PaymobClient.IntentionResult intention;
        try {
            intention = paymobClient.createIntention(
                    provider.getSecretKey(), provider.getBaseUrl(),
                    amountCents, targetCurrency,
                    integrationId, tx.getId().toString(),
                    billingData, customer, items,
                    provider.getNotificationUrl(),
                    redirectionUrl);
        } catch (com.buyology.ecommerce.payment.exception.PaymentGatewayException e) {
            throw e;
        } catch (Exception e) {
            log.error("[PAYMENT] Paymob intention creation failed", e);
            throw new com.buyology.ecommerce.payment.exception.PaymentGatewayException(
                    "Payment gateway error: "
                            + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()),
                    e);
        }

        log.info("[PAYMENT] Created Paymob Intention: id={}, paymobOrderId={}", intention.intentionId(), intention.paymobOrderId());

        // 3. Update transaction with Paymob IDs
        return finalizeTransactionWithProvider(tx.getId(), intention);
    }

    /**
     * The cart-first branch: a payment with no order yet, for the amount the client asked to pay.
     *
     * <p>Neither client uses it any more, and it is the one path here that charges the client's number,
     * so it should go. It has not gone yet because an installed app cannot be updated at once and an
     * older build may still depend on it. So every use is logged, for the owner to read before setting
     * {@code PAYMENTS_CART_FIRST_ENABLED=false}, which needs a redeploy but no new code. While it stays
     * open the amount is settled by {@link PaidAmountPolicy}, which sends anything short to review.
     *
     * <p>The cart must be the caller's. The order is built for the cart's owner, so without this one
     * shopper's payment could put an order on another shopper's account.
     */
    private void admitCartFirst(InitiatePaymentRequest req) {
        if (!cartFirstEnabled) {
            log.warn("[PAYMENT] Refused a cart-first payment on cart {}: the branch is switched off",
                    req.getCartId());
            throw new IllegalArgumentException("Please update the app to complete this payment.");
        }
        log.warn("[PAYMENT] Cart-first payment on cart {} for {} {}: this branch is due to be removed",
                req.getCartId(), req.getAmount(), req.getCurrency());
        var cart = cartRepository.findById(req.getCartId())
                .orElseThrow(() -> new IllegalArgumentException("Cart not found"));
        SecurityUtils.requireSelfOrAdmin(cart.getAuthCredential() == null ? null : cart.getAuthCredential().getUserId());
    }

    /**
     * Re-initiate payment for an existing order still awaiting payment ("pay again"
     * from the orders page). Reuses {@link #initiatePayment} — which already binds the
     * payer to the principal, checks order ownership, and reconciles the amount.
     */
    @Transactional
    public PaymentInitiatedResponse repayOrder(UUID orderId, RepayOrderRequest req) {
        var order = orderRepoProvider.getObject().findById(orderId)
                .orElseThrow(() -> new NoSuchElementException("Order not found: " + orderId));
        if (order.getStatus() != com.buyology.ecommerce.order.domain.enums.OrderStatus.PENDING_PAYMENT) {
            throw new IllegalStateException("This order is not awaiting payment");
        }
        // A cash order sits in PENDING_PAYMENT for its whole fulfilment journey — that is what lets
        // it be packed and dispatched before the money arrives — so the status check above does not
        // rule it out the way it rules out an already-settled card order. Without this, a customer
        // could pay at the gateway for an order whose cash is still due at the door, and be charged
        // twice for the same goods.
        if (order.isCashOnDelivery()) {
            throw new IllegalStateException(
                    "This order is being paid in cash on delivery and cannot be paid online.");
        }
        // Ownership is enforced inside initiatePayment (order.userId == principal).
        InitiatePaymentRequest ip = new InitiatePaymentRequest();
        ip.setAppOrderId(orderId);
        ip.setCartId(order.getCartId());
        // customerId is an auth_credentials.id (what checkPaymentReadiness resolves).
        ip.setCustomerId(order.getAuthCredentialId());
        ip.setMethodType(req.getMethodType());
        ip.setAmount(order.getTotalAmount());
        ip.setCurrency(order.getCurrency());
        // Left null-safe on purpose: initiatePayment resolves the payer's email from the order
        // when the caller sends none, which is exactly this path. "Pay again" never sent one, and
        // Paymob rejects the "NA" placeholder as an invalid address rather than ignoring it, so
        // every repay attempt failed at the gateway.
        ip.setCustomerEmail(req.getCustomerEmail());
        ip.setCustomerPhone(order.getRecipientPhone());
        ip.setBillingName(((order.getRecipientFirstName() == null ? "" : order.getRecipientFirstName())
                + " " + (order.getRecipientLastName() == null ? "" : order.getRecipientLastName())).trim());
        ip.setRedirectionUrl(req.getRedirectionUrl());
        return initiatePayment(ip);
    }

    /** The account email for an order's owner — what the customer actually receives receipts at. */
    private String accountEmailFor(UUID userId) {
        if (userId == null) return null;
        return authCredentialRepo.findByUserId(userId).stream()
                .map(com.buyology.ecommerce.auth.domain.AuthCredentials::getEmail)
                .filter(e -> e != null && !e.isBlank())
                .findFirst().orElse(null);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    /**
     * Initiate a STANDALONE Paymob charge for a courier fee — a refund return pickup, a repair
     * device pickup/return, or a sell-request device pickup/return.
     * Unlike {@link #initiatePayment}, this is not tied to a cart or order: the transaction is
     * tagged with the matching {@link PaymentPurpose} and linked to the owning refund / repair /
     * sell request, so the webhook routes its success back to that module (advancing a refund to
     * COURIER_REQUESTED, a repair or sell request to AWAITING_DEVICE, …). Refund fees are
     * additionally reported as delivery-fee revenue.
     * Card only — instalment providers don't make sense for a small fee.
     */
    @Transactional
    public PaymentInitiatedResponse initiateCourierFeePayment(CourierFeeChargeRequest req) {
        // req.customerId() is an auth_credentials.id, but checkPaymentReadiness keys by the
        // users.id principal (userRepo.findById + requireSelfOrAdmin) — passing the credential
        // id makes findUser throw (→ 500). Resolve the owning user first, then check readiness.
        UUID ownerUserId = authCredentialRepo.findById(req.customerId())
                .map(c -> c.getUserId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown payer for courier fee: " + req.customerId()));
        userProfileService.checkPaymentReadiness(ownerUserId);

        // Exactly one of repairId / sellRequestId / refundRequestId is set — that picks the
        // purpose, the resume lookup and the paid-event the webhook publishes.
        boolean isRepair = req.repairId() != null;
        boolean isSell = req.sellRequestId() != null;
        PaymentPurpose purpose = isRepair ? PaymentPurpose.REPAIR_COURIER_FEE
                : isSell ? PaymentPurpose.SELL_COURIER_FEE
                : PaymentPurpose.COURIER_RETURN_FEE;

        // EXACTLY ONE courier-fee charge per refund/repair/sell request. Re-selecting courier must
        // reuse the existing non-terminal charge, never create a second transaction/intention — a
        // duplicate collides on a unique payment_transactions column → 409. So we resume the same
        // charge.
        List<PaymentStatus> resumable = List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING);
        PaymentTransaction existing = isRepair
                ? transactionRepo.findFirstByRepairIdAndPurposeAndStatusInOrderByCreatedAtDesc(
                        req.repairId(), purpose, resumable).orElse(null)
                : isSell
                ? transactionRepo.findFirstBySellRequestIdAndPurposeAndStatusInOrderByCreatedAtDesc(
                        req.sellRequestId(), purpose, resumable).orElse(null)
                : (req.refundRequestId() == null ? null
                        : transactionRepo.findFirstByRefundRequestIdAndPurposeAndStatusInOrderByCreatedAtDesc(
                                req.refundRequestId(), purpose, resumable).orElse(null));

        PaymentProvider provider = providerRepo.findFirstByIsActiveTrue()
                .orElseThrow(() -> new IllegalStateException("No active payment provider configured"));
        PaymentMethodConfig config = methodConfigRepo
                .findByProviderAndMethodTypeAndIsActiveTrue(provider, PaymentMethodType.CARD)
                .orElseThrow(() -> new IllegalStateException("No active card config for courier fee payment"));

        // Existing charge already has a live Paymob intention → resume it (return its checkout URL).
        if (existing != null && existing.getPaymentKeyToken() != null) {
            String resumeUrl = provider.getBaseUrl()
                    + "/unifiedcheckout/?publicKey=" + provider.getPublicKey()
                    + "&clientSecret=" + existing.getPaymentKeyToken();
            log.info("[COURIER-FEE] Resuming pending charge {} ({})", existing.getId(),
                    courierFeeSubject(req));
            return buildInitiatedResponse(existing, existing.getPaymentKeyToken(), resumeUrl);
        }

        String targetCurrency = "AED";
        BigDecimal convertedAmount = currencyExchangeService.convert(req.amount(), req.currency(), targetCurrency);
        long amountCents = convertedAmount
                .multiply(BigDecimal.valueOf(100))
                .setScale(0, java.math.RoundingMode.HALF_UP)
                .longValueExact();

        // The courier collects FROM the customer's address, so we know it — there was never a
        // reason to send Paymob "NA" for every line of it. Default address first; any address
        // beats none on the checkout page.
        UserAddress feeAddress = addressRepo.findByUserIdPreferringDefault(ownerUserId).stream()
                .findFirst().orElse(null);
        String feeEmail = firstNonBlank(req.customerEmail(), accountEmailFor(ownerUserId));
        ObjectNode billingData = buildCourierFeeBilling(req, feeAddress, feeEmail);

        ObjectNode customer = objectMapper.createObjectNode();
        customer.put("email", coalesce(feeEmail, "NA"));
        String[] nameParts = req.billingName() != null ? req.billingName().split(" ", 2) : new String[]{"NA", "NA"};
        customer.put("first_name", nameParts[0]);
        customer.put("last_name", nameParts.length > 1 ? nameParts[1] : "NA");
        if (req.customerPhone() != null) {
            customer.put("phone_number", req.customerPhone());
        }

        ArrayNode items = objectMapper.createArrayNode();
        ObjectNode item = objectMapper.createObjectNode();
        item.put("name", isRepair ? "Repair courier fee"
                : isSell ? "Sell request courier fee"
                : "Courier return pickup fee");
        item.put("amount", amountCents);
        item.put("description", courierFeeSubject(req));
        item.put("quantity", 1);
        items.add(item);

        int integrationId = Integer.parseInt(config.getIntegrationId());

        // Reuse the existing (tokenless) charge if present, else create a fresh one — never a
        // second row for the same refund. createIntention uses the tx id as merchant_order_id.
        PaymentTransaction tx = (existing != null) ? existing
                : savePendingCourierFeeTransaction(req, config, convertedAmount, amountCents, targetCurrency);

        String redirectionUrl = redirectPolicy.resolve(req.redirectionUrl());

        PaymobClient.IntentionResult intention = paymobClient.createIntention(
                provider.getSecretKey(), provider.getBaseUrl(),
                amountCents, targetCurrency,
                integrationId, tx.getId().toString(),
                billingData, customer, items,
                provider.getNotificationUrl(),
                redirectionUrl);

        log.info("[COURIER-FEE] Created Paymob Intention for {}: tx={}, intention={}",
                courierFeeSubject(req), tx.getId(), intention.intentionId());

        return finalizeTransactionWithProvider(tx.getId(), intention);
    }

    /** "Repair request {id}" / "Sell request {id}" / "Refund request {id}" — for logs and Paymob line items. */
    private static String courierFeeSubject(CourierFeeChargeRequest req) {
        if (req.repairId() != null) return "Repair request " + req.repairId();
        if (req.sellRequestId() != null) return "Sell request " + req.sellRequestId();
        return "Refund request " + req.refundRequestId();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentTransaction savePendingCourierFeeTransaction(CourierFeeChargeRequest req,
                                                               PaymentMethodConfig config,
                                                               BigDecimal amount,
                                                               long amountCents,
                                                               String currency) {
        boolean isRepair = req.repairId() != null;
        boolean isSell = req.sellRequestId() != null;
        PaymentTransaction tx = new PaymentTransaction();
        tx.setPurpose(isRepair ? PaymentPurpose.REPAIR_COURIER_FEE
                : isSell ? PaymentPurpose.SELL_COURIER_FEE
                : PaymentPurpose.COURIER_RETURN_FEE);
        if (isRepair) {
            tx.setRepairId(req.repairId());
        } else if (isSell) {
            tx.setSellRequestId(req.sellRequestId());
        } else {
            tx.setRefundRequestId(req.refundRequestId());
        }
        tx.setMethodConfig(config);
        tx.setMethodType(PaymentMethodType.CARD);
        tx.setAmount(amount);
        tx.setAmountCents(amountCents);
        tx.setCurrency(currency);
        tx.setStatus(PaymentStatus.PENDING);
        tx.setCustomerId(req.customerId());
        tx.setCustomerEmail(req.customerEmail());
        tx.setCustomerPhone(req.customerPhone());
        tx.setBillingName(req.billingName());
        tx = transactionRepo.save(tx);
        log.info("[COURIER-FEE] Committed PENDING courier-fee transaction: id={}, {}", tx.getId(),
                courierFeeSubject(req));
        return tx;
    }

    /**
     * Billing block for a standalone courier fee.
     *
     * <p>Every address line here used to be the literal string "NA", so a customer paying for a
     * device pickup saw a Paymob page with no address on it at all — which reads as a broken or
     * spoofed checkout at exactly the moment they are asked to enter card details. The fee is for a
     * courier coming to their door, so the address is not merely available, it is the whole point.
     */
    private ObjectNode buildCourierFeeBilling(CourierFeeChargeRequest req, UserAddress address,
                                              String payerEmail) {
        String[] nameParts = req.billingName() != null ? req.billingName().split(" ", 2) : new String[]{"NA", "NA"};
        ObjectNode n = objectMapper.createObjectNode();
        n.put("first_name", nameParts[0]);
        n.put("last_name", nameParts.length > 1 ? nameParts[1] : "NA");
        n.put("phone_number", coalesce(req.customerPhone(),
                address != null ? address.getPhoneNumber() : null, "NA"));
        n.put("apartment", coalesce(address != null ? address.getAddressLine2() : null, "NA"));
        n.put("floor", "NA");
        n.put("street", coalesce(address != null ? address.getAddressLine1() : null, "NA"));
        n.put("building", "NA");
        n.put("city", coalesce(address != null ? address.getCity() : null, "NA"));
        n.put("country", coalesce(address != null ? address.getCountry() : null, "AE"));
        n.put("state", coalesce(address != null ? address.getState() : null,
                address != null ? address.getCity() : null, "NA"));
        n.put("postal_code", coalesce(address != null ? address.getPostalCode() : null, "NA"));
        n.put("email", coalesce(payerEmail, req.customerEmail(), "NA"));
        return n;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentTransaction savePendingTransaction(InitiatePaymentRequest req,
                                                     PaymentProvider provider, 
                                                     PaymentMethodConfig config,
                                                     BigDecimal amount,
                                                     long amountCents,
                                                     String currency) {
        PaymentTransaction tx = new PaymentTransaction();
        tx.setAppOrderId(req.getAppOrderId());
        tx.setCartId(req.getCartId());
        tx.setMethodConfig(config);
        tx.setMethodType(req.getMethodType());
        tx.setAmount(amount);
        tx.setAmountCents(amountCents);
        tx.setCurrency(currency);
        tx.setStatus(PaymentStatus.PENDING);
        tx.setCustomerId(req.getCustomerId());
        tx.setCustomerEmail(req.getCustomerEmail());
        tx.setCustomerPhone(req.getCustomerPhone());
        tx.setBillingName(req.getBillingName());
        tx.setMetadata(buildOrderMetadata(req));
        
        tx = transactionRepo.save(tx);
        log.info("[PAYMENT] Committed PENDING transaction: id={}, cartId={}", tx.getId(), tx.getCartId());
        return tx;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentInitiatedResponse finalizeTransactionWithProvider(UUID transactionId, 
                                                                   PaymobClient.IntentionResult intention) {
        PaymentTransaction tx = transactionRepo.findById(transactionId)
                .orElseThrow(() -> new NoSuchElementException("Transaction not found: " + transactionId));
        
        tx.setIntentionId(intention.intentionId());
        tx.setPaymobOrderId(intention.paymobOrderId());
        tx.setPaymentKeyToken(intention.clientSecret());
        transactionRepo.save(tx);

        String checkoutUrl = tx.getMethodConfig().getProvider().getBaseUrl()
                + "/unifiedcheckout/?publicKey=" + tx.getMethodConfig().getProvider().getPublicKey()
                + "&clientSecret=" + intention.clientSecret();

        return buildInitiatedResponse(tx, intention.clientSecret(), checkoutUrl);
    }

    // =========================================================================
    // Webhook handling
    // =========================================================================

    /**
     * Applies one signed Paymob callback.
     *
     * @return false when Paymob should deliver it again, because nothing is settled and a later
     *         delivery could finish it; true when this delivery is finished with
     */
    @Transactional
    public boolean handleWebhook(String rawPayload, String receivedHmac) {
        return handleWebhook(rawPayload, receivedHmac, null);
    }

    /** @param sourceIp where the delivery came from, kept with a rejected one; may be null */
    @Transactional
    public boolean handleWebhook(String rawPayload, String receivedHmac, String sourceIp) {
        PaymentProvider provider = providerRepo.findFirstByIsActiveTrue()
                .orElseThrow(() -> new IllegalStateException("No active payment provider"));

        // 0. VERIFY HMAC FIRST. An invalid signature is rejected immediately —
        //    before resolving any transaction, touching the idempotency ledger,
        //    or mutating any state. (Audit-log the rejection, then abort.)
        boolean hmacValid = validateHmac(rawPayload, receivedHmac, provider.getHmacSecret());
        if (!hmacValid) {
            log.warn("[WEBHOOK] Rejecting webhook with invalid HMAC; no state will be mutated");
            saveWebhookEvent(provider, null, null, false, rejectedDelivery(rawPayload, sourceIp), "Invalid HMAC");
            return true;
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(rawPayload);
        } catch (Exception e) {
            log.error("[WEBHOOK] Failed to parse payload JSON", e);
            throw new RuntimeException("Invalid JSON", e);
        }

        JsonNode obj = root.has("obj") ? root.get("obj") : root;
        String providerTxnIdStr = obj.has("id") ? obj.get("id").asText() : null;
        Long providerTxnId = (providerTxnIdStr != null) ? Long.valueOf(providerTxnIdStr) : null;

        String maybeMoid = gatewayMerchantReference(obj);

        // The route is chosen by the signed Paymob order id. The reference is not signed, so a CRED-
        // reference on a callback proves nothing: an order payment keeps resolving to its order, and
        // a reference alone can only reach the gateway-proven route in settleCreditPayback.
        Long signedOrderId = signedOrderId(obj);
        com.buyology.ecommerce.membership.domain.CreditPaybackAttempt payback = signedOrderId == null
                ? null : paybackAttemptRepo.findByPaymobOrderId(signedOrderId).orElse(null);
        PaymentTransaction transaction = payback != null ? null : resolveTransactionFromPayload(root);
        boolean claimsPayback = maybeMoid != null && maybeMoid.startsWith(
                com.buyology.ecommerce.membership.service.CreditPaybackService.MERCHANT_ID_PREFIX);
        if (payback == null && transaction == null && !claimsPayback) {
            log.error("[WEBHOOK] No local payment matches Paymob transaction {}; leaving the event retryable", providerTxnIdStr);
            saveWebhookEvent(provider, null, providerTxnIdStr, true, rawPayload, "Unresolved transaction");
            return true;
        }

        // 1. TRUE IDEMPOTENCY (INSERT-first). Reserve this event in the ledger before changing
        //    anything. A duplicate/replayed delivery collides on the UNIQUE constraint and is
        //    skipped — protecting both the normal and CRED- branches from double-processing (e.g.
        //    double credit on the payback flow).
        //
        //    The key is the transaction id PLUS THE OUTCOME IT REPORTS, and the outcome half is
        //    not optional. Paymob sends one terminal webhook for a card, but an instalment payment
        //    (Tabby, Tamara) reports pending first and success later, on the SAME transaction id.
        //    Keyed on the id alone, that success collided with the earlier pending row and was
        //    discarded as a replay: the money was taken, the transaction stayed PROCESSING and the
        //    order sat in PENDING_PAYMENT forever — never dispatched, never acknowledged. Only
        //    BNPL was affected, which is exactly how it presented.
        //
        //    Including the outcome keeps genuine replays idempotent (the same event carries the
        //    same outcome) while letting a real state change through. The terminal-status check
        //    below is the second guard: a success that arrives twice still only lands once.
        String outcomeKey = webhookOutcome(obj);
        String baseKey = providerTxnIdStr != null ? providerTxnIdStr : maybeMoid;
        String eventKey = baseKey == null ? null : baseKey + ":" + outcomeKey;
        if (baseKey == null) {
            log.error("[WEBHOOK] No event key (txn id / merchant_order_id) in payload");
            saveWebhookEvent(provider, null, null, true, rawPayload, "No event key");
            return true;
        }

        // 2. B2B credit payback: no PaymentTransaction row, and its own rules.
        if (transaction == null) {
            return settleCreditPayback(provider, payback, obj, rawPayload, providerTxnIdStr, eventKey);
        }

        // 3. A signature only says who sent this, so a success is a reason to ask Paymob, not an
        //    answer. Asked before the event is claimed and before the row is locked: a delivery that
        //    cannot be confirmed must leave the event free for a retry and the payment for the sweep.
        JsonNode confirmed = null;
        if (isSuccess(obj) && !isTerminal(transaction.getStatus())) {
            GatewayConfirmation answer = confirmSuccessAtGateway(transaction, obj, providerTxnIdStr);
            if (answer.refusal() != null) {
                saveWebhookEvent(provider, transaction, providerTxnIdStr, true, rawPayload, answer.refusal());
                return !answer.deliverAgain();
            }
            confirmed = answer.reply();
        }

        if (!reserveEventKey(eventKey)) {
            log.info("[WEBHOOK] Duplicate/replayed event {} — already processed. Skipping.", eventKey);
            return true;
        }

        // Lock and re-read before deciding, as the re-check and the sweep do. Without it a webhook
        // that read the row before a sweep settled it could overwrite SUCCESS and publish again.
        entityManager.refresh(transaction, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        log.info("[WEBHOOK] Matched to Transaction: id={}, currentStatus={}", transaction.getId(), transaction.getStatus());

        if (isTerminal(transaction.getStatus())) {
            log.info("[WEBHOOK] Transaction {} already terminal ({}). Skipping.", transaction.getId(), transaction.getStatus());
            saveWebhookEvent(provider, transaction, providerTxnIdStr, true, rawPayload, null);
            return true;
        }

        // 4. Process status update
        try {
            PaymentStatus before = transaction.getStatus();
            applyWebhookToTransaction(transaction, confirmed != null ? confirmed : obj, providerTxnId);
            transactionRepo.saveAndFlush(transaction);

            log.info("[WEBHOOK] Transaction {} updated to {}", transaction.getId(), transaction.getStatus());

            if (transaction.getStatus() != before) {
                publishSettlementEvents(transaction);
            }

            saveWebhookEvent(provider, transaction, providerTxnIdStr, hmacValid, rawPayload, null);
            return true;
        } catch (Exception e) {
            log.error("[WEBHOOK] Error processing transaction {}", transaction.getId(), e);
            saveWebhookEvent(provider, transaction, providerTxnIdStr, hmacValid, rawPayload, e.getMessage());
            throw e;
        }
    }

    /**
     * A repayment of B2B credit, which has no PaymentTransaction row of its own.
     *
     * <p>Credit is spendable money, so this is the callback worth forging, and nothing it says is
     * believed on its own: its fields must have their one exact form, and Paymob's own record has to
     * confirm the amount. No sweep covers paybacks, so a delivery that could not be confirmed asks to
     * be sent again. One that is refused stays in the audit table, with its reason, for a person.
     *
     * @param attempt the checkout the signed order id names; null for one with no stored attempt,
     *                such as a checkout opened by the previous image, which Paymob must then prove
     */
    private boolean settleCreditPayback(PaymentProvider provider,
                                        com.buyology.ecommerce.membership.domain.CreditPaybackAttempt attempt,
                                        JsonNode obj, String rawPayload, String providerTxnId, String eventKey) {
        if (!isSuccess(obj)) {
            if (reserveEventKey(eventKey)) {
                log.info("[WEBHOOK][CRED] Non-success webhook for transaction {}, skipping", providerTxnId);
                saveWebhookEvent(provider, null, providerTxnId, true, rawPayload, "non-success");
            }
            return true;
        }

        PaybackProof proof = provePayback(provider, attempt, obj, providerTxnId);
        if (proof.refusal() != null) {
            log.error("[WEBHOOK][CRED] Transaction {} not credited: {}", providerTxnId, proof.refusal());
            saveWebhookEvent(provider, null, providerTxnId, true, rawPayload, proof.refusal());
            return !proof.deliverAgain();
        }
        if (!reserveEventKey(eventKey)) {
            log.info("[WEBHOOK][CRED] Duplicate/replayed event {} — already processed. Skipping.", eventKey);
            return true;
        }

        try {
            BigDecimal amountAed = BigDecimal.valueOf(proof.amountCents()).movePointLeft(2);
            BigDecimal credited = creditPaybackProvider.getObject().markPaid(proof.reference(), amountAed);
            if (attempt != null) {
                attempt.setSettledAt(Instant.now());
                paybackAttemptRepo.save(attempt);
            }
            saveWebhookEvent(provider, null, providerTxnId, true, rawPayload,
                    credited.signum() > 0 ? null : "Paid at Paymob but nothing was owed: needs a person");
        } catch (Exception e) {
            log.error("[WEBHOOK][CRED] markPaid failed for {}", proof.reference(), e);
            saveWebhookEvent(provider, null, providerTxnId, true, rawPayload, e.getMessage());
            throw e;
        }
        return true;
    }

    /** What a payback may be credited as, or why it may not. */
    private record PaybackProof(String reference, long amountCents, String refusal, boolean deliverAgain) {
        static PaybackProof proven(String reference, long amountCents) {
            return new PaybackProof(reference, amountCents, null, false);
        }
        static PaybackProof refused(String why) {
            return new PaybackProof(null, 0, why, false);
        }
        static PaybackProof tryLater(String why) {
            return new PaybackProof(null, 0, why, true);
        }
    }

    private PaybackProof provePayback(PaymentProvider provider,
                                      com.buyology.ecommerce.membership.domain.CreditPaybackAttempt attempt,
                                      JsonNode obj, String providerTxnId) {
        String cardIntegration = methodConfigRepo
                .findByProviderAndMethodTypeAndIsActiveTrue(provider, PaymentMethodType.CARD)
                .map(PaymentMethodConfig::getIntegrationId).orElse(null);
        String malformed = PaymobCallbackFormat.problem(obj, cardIntegration, paymobProperties.getOwnerId());
        if (malformed != null) {
            return PaybackProof.refused("Credit payback refused: bad " + malformed);
        }

        JsonNode reply;
        try {
            reply = paymobClient.getTransaction(provider.getSecretKey(), provider.getApiKey(),
                    provider.getBaseUrl(), providerTxnId);
        } catch (RuntimeException gatewayFailure) {
            log.warn("[WEBHOOK][CRED] Could not confirm transaction {}: {}", providerTxnId,
                    gatewayFailure.getMessage());
            return PaybackProof.tryLater("Paymob could not be asked to confirm this payback");
        }
        if (reply == null || !providerTxnId.equals(reply.path("id").asText()) || !isPaid(reply)) {
            return PaybackProof.refused("Credit payback refused: Paymob does not confirm it");
        }

        long paidCents = reply.path("amount_cents").asLong(-1L);
        Long replyOrderId = gatewayOrderId(reply);
        if (paidCents != obj.path("amount_cents").asLong(-2L) || !"AED".equalsIgnoreCase(reply.path("currency").asText())
                || replyOrderId == null || !replyOrderId.equals(signedOrderId(obj))) {
            return PaybackProof.refused("Credit payback refused: Paymob's record does not match the callback");
        }
        if (attempt != null) {
            if (attempt.getSettledAt() != null) {
                return PaybackProof.refused("Credit payback refused: this checkout was already credited");
            }
            if (paidCents != attempt.getAmountCents()) {
                return PaybackProof.refused("Credit payback refused: not the amount this checkout charged");
            }
            return PaybackProof.proven(attempt.getMerchantOrderId(), paidCents);
        }

        // Only Paymob's own record of the reference counts here, never the one on the callback.
        String reference = gatewayMerchantReference(reply);
        if (reference == null || !reference.startsWith(
                com.buyology.ecommerce.membership.service.CreditPaybackService.MERCHANT_ID_PREFIX)) {
            return PaybackProof.refused("Credit payback unproven: needs manual review against Paymob");
        }
        // Before the ledger key carried its outcome an event was held under the bare id, which the
        // claim would not collide with, and Paymob's record of an old payment still reads as paid.
        if (processedWebhookEventRepo.existsByEventKey(providerTxnId)) {
            return PaybackProof.refused("Credit payback refused: this transaction was already processed");
        }
        return PaybackProof.proven(reference, paidCents);
    }

    /**
     * Paymob's answer about a callback that reports success.
     *
     * @param reply        Paymob's own record, when it confirms the payment
     * @param refusal      why nothing may settle, for the audit row; null when {@code reply} is set
     * @param deliverAgain whether a later delivery could get a different answer
     */
    private record GatewayConfirmation(JsonNode reply, String refusal, boolean deliverAgain) {
        static GatewayConfirmation confirmed(JsonNode reply) {
            return new GatewayConfirmation(reply, null, false);
        }
        static GatewayConfirmation refused(String why) {
            return new GatewayConfirmation(null, why, false);
        }
        static GatewayConfirmation tryLater(String why) {
            return new GatewayConfirmation(null, why, true);
        }
    }

    /**
     * Asks Paymob whether the success a callback reports is real.
     *
     * <p>The HMAC proves only that the sender holds the secret, and that secret has been in git
     * history. So nothing settles on a signature: the transaction it names has to exist at Paymob,
     * be paid, and match this attempt. A refusal leaves the payment exactly as it was, so the
     * settlement sweep, which asks the same question, can still finish it.
     *
     * <p>Runs inside the webhook's transaction but before any write or row lock, as the re-check
     * does, so nothing waits on a lock while Paymob is slow. The pooled connection is held meanwhile,
     * though, and that pool is shared: the lookup makes up to three calls, so up to 45 seconds if Paymob
     * times out on all of them. Only a signed callback gets this far.
     */
    private GatewayConfirmation confirmSuccessAtGateway(PaymentTransaction tx, JsonNode callback,
                                                        String providerTxnId) {
        if (isReversal(callback)) {
            recordReversal(tx, providerTxnId, "WEBHOOK");
            return GatewayConfirmation.refused("Reversal of an unsettled payment");
        }
        if (!isPaid(callback)) {
            log.warn("[WEBHOOK] Transaction {} reports success but is not a completed payment; leaving "
                    + "attempt {} as it is", providerTxnId, tx.getId());
            return GatewayConfirmation.refused("Success without a completed payment");
        }
        if (providerTxnId == null) {
            return GatewayConfirmation.refused("Success with no transaction id to confirm");
        }

        PaymentProvider provider = providerFor(tx);
        JsonNode reply;
        try {
            reply = paymobClient.getTransaction(provider.getSecretKey(), provider.getApiKey(),
                    provider.getBaseUrl(), providerTxnId);
        } catch (RuntimeException gatewayFailure) {
            log.warn("[WEBHOOK] Could not confirm Paymob transaction {} for attempt {}; it stays "
                    + "unsettled for a redelivery or the sweep: {}", providerTxnId, tx.getId(),
                    gatewayFailure.getMessage());
            return GatewayConfirmation.tryLater(COULD_NOT_ASK_PAYMOB);
        }
        if (reply == null || !providerTxnId.equals(reply.path("id").asText())) {
            log.error("[WEBHOOK] Paymob has no record of signed transaction {} for attempt {}",
                    providerTxnId, tx.getId());
            return GatewayConfirmation.refused("Paymob did not return this transaction");
        }
        if (isReversal(reply)) {
            recordReversal(tx, providerTxnId, "WEBHOOK");
            return GatewayConfirmation.refused("Reversal of an unsettled payment");
        }
        if (!isPaid(reply)) {
            log.warn("[WEBHOOK] Paymob does not confirm the signed success of transaction {} for "
                    + "attempt {}", providerTxnId, tx.getId());
            return GatewayConfirmation.tryLater(PAYMOB_HAS_NOT_CONFIRMED);
        }
        if (!belongsByReference(tx, reply) || !webhookMoneyMatchesTransaction(tx, reply)) {
            log.error("[WEBHOOK] Paymob's record of transaction {} does not match attempt {}",
                    providerTxnId, tx.getId());
            return GatewayConfirmation.refused("Paymob's record does not match this payment");
        }
        return GatewayConfirmation.confirmed(reply);
    }

    /**
     * Makes a reversal of a never-settled payment somebody's problem.
     *
     * <p>UNEXPECTED_ORDER_STATE, not a kind of its own: this is the "automation must not move money"
     * case, and here the money has already gone back, so it must never reach the automatic refunds.
     */
    private void recordReversal(PaymentTransaction tx, String providerTxnId, String detectedBy) {
        anomalyService.recordAndAlert(com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.UNEXPECTED_ORDER_STATE,
                tx, tx.getAppOrderId(), null,
                "Paymob reports transaction " + providerTxnId + " as refunded or voided while this "
                        + "payment was never settled here. Nothing was settled.", detectedBy);
    }

    /**
     * Reconstructs a webhook-shaped Paymob payload from the flat REDIRECT ("transaction
     * response callback") query parameters, so a browser redirect can be confirmed
     * through the exact same {@link #handleWebhook} path as the server-to-server
     * webhook — a resilient fallback for when the webhook is delayed, blocked, or
     * misconfigured.
     *
     * Paymob signs the redirect params with the SAME HMAC scheme as the webhook, over
     * the same canonical field set, so the reconstructed {@code {"obj": {...}, "type":
     * "TRANSACTION"}} payload verifies against the redirect's {@code hmac}. handleWebhook
     * then applies the full tested path: HMAC verification, the INSERT-first idempotency
     * ledger, transaction resolution, status transition, and the underpayment guard.
     * Because the idempotency key is the Paymob transaction id — identical to the real
     * webhook's — this can never double-process: whichever of the redirect or the
     * webhook arrives first wins and the other is skipped.
     *
     * Returns {@code null} when the params are absent or unsigned; the caller must then
     * not attempt confirmation. This method is intentionally side-effect-free: the caller
     * invokes the proxied {@link #handleWebhook} with the result so that method's own
     * {@code @Transactional} boundary and AFTER_COMMIT event apply (calling handleWebhook
     * from inside this class would self-invoke and bypass the transactional proxy).
     */
    public String buildRedirectWebhookPayload(Map<String, String> params) {
        if (params == null) return null;
        String hmac = params.get("hmac");
        if (hmac == null || hmac.isBlank()) {
            log.warn("[REDIRECT-CONFIRM] Missing hmac in redirect params — ignoring");
            return null;
        }

        // Canonical scalar fields, carried flat in the redirect query string. We copy
        // them as strings; the HMAC validator and status logic both read them via
        // asText()/asBoolean(), which treat "true"/"false"/numeric strings correctly,
        // and Paymob signs these same string representations.
        ObjectNode obj = objectMapper.createObjectNode();
        String[] flatFields = {
                "amount_cents", "created_at", "currency", "error_occured",
                "has_parent_transaction", "id", "integration_id", "is_3d_secure",
                "is_auth", "is_capture", "is_refunded", "is_standalone_payment",
                "is_voided", "owner", "pending", "success"
        };
        for (String f : flatFields) {
            String v = params.get(f);
            if (v != null) obj.put(f, v);
        }

        // The HMAC concatenation and transaction resolution both read order.id; the
        // redirect carries it flat as "order".
        String orderId = params.get("order");
        if (orderId != null) {
            ObjectNode order = objectMapper.createObjectNode();
            order.put("id", orderId);
            obj.set("order", order);
        }

        // source_data.{pan,sub_type,type} participate in the HMAC.
        ObjectNode src = objectMapper.createObjectNode();
        if (params.get("source_data.pan") != null) src.put("pan", params.get("source_data.pan"));
        if (params.get("source_data.sub_type") != null) src.put("sub_type", params.get("source_data.sub_type"));
        if (params.get("source_data.type") != null) src.put("type", params.get("source_data.type"));
        obj.set("source_data", src);

        // data.message / data.txn_response_code feed the failure reason and code on declined
        // transactions (neither is signed — they are diagnostic only and never authorize anything).
        if (params.get("data.message") != null || params.get("data.txn_response_code") != null) {
            ObjectNode data = objectMapper.createObjectNode();
            if (params.get("data.message") != null) data.put("message", params.get("data.message"));
            if (params.get("data.txn_response_code") != null) {
                data.put("txn_response_code", params.get("data.txn_response_code"));
            }
            obj.set("data", data);
        }

        ObjectNode root = objectMapper.createObjectNode();
        root.set("obj", obj);
        root.put("type", "TRANSACTION");

        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.warn("[REDIRECT-CONFIRM] Failed to build payload from redirect params: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Ask Paymob what an order's payment really did, and settle the order if it was paid.
     *
     * <p>The recovery path for a payment the gateway took but our side never recorded — a lost or
     * blocked webhook, or (until it was fixed) an instalment settlement discarded as a duplicate.
     * The customer has paid; the order is sitting in PENDING_PAYMENT; nothing but a human noticing
     * will ever move it.
     *
     * <p>It deliberately reuses the webhook's own logic end to end: the same money-match guard,
     * the same status mapping, the same events. Paymob's answer to a transaction query carries the
     * same fields as its webhook body, so it can be fed straight in. This does NOT trust the
     * caller's opinion that a payment succeeded — only what the gateway says, checked against what
     * the transaction was supposed to cost.
     *
     * <p>Idempotent: a transaction already in a terminal state is returned untouched, so pressing
     * the button twice cannot dispatch an order twice.
     */
    @Transactional
    public RecheckResult recheckOrderPayment(UUID orderId, String providerTransactionIdOverride) {
        List<PaymentTransaction> all = transactionRepo.findAllByAppOrderId(orderId);
        PaymentTransaction successful = all.stream()
                .filter(t -> t.getStatus() == PaymentStatus.SUCCESS).findFirst().orElse(null);
        if (successful != null) {
            var orders = orderRepoProvider.getIfAvailable();
            var order = orders == null ? null : orders.findById(orderId).orElse(null);
            if (order != null && order.getStatus() == OrderStatus.PENDING_PAYMENT) {
                // The payment commit survived but its AFTER_COMMIT order listener did not.
                // Retry the normal paid path; never report the order as repaired merely because
                // the payment row says SUCCESS.
                publishSettlementEvents(successful);
                return new RecheckResult(true, PaymentStatus.SUCCESS.name(),
                        "Payment is confirmed. Order settlement has been retried; refresh the order to check its status.");
            }
            return new RecheckResult(true, PaymentStatus.SUCCESS.name(),
                    "This order already has a settled payment.");
        }

        // Every unsettled attempt, newest first. An order can carry several — a card try, then an
        // instalment try, or a reload of the payment page — and the paid one is not necessarily
        // the newest, nor the one the gateway happened to tell us about.
        boolean typedIdProvided = providerTransactionIdOverride != null && !providerTransactionIdOverride.isBlank();
        List<PaymentStatus> unsettled = typedIdProvided
                ? List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING, PaymentStatus.FAILED)
                : List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING);
        List<PaymentTransaction> attempts = all.stream()
                .filter(t -> unsettled.contains(t.getStatus()))
                .sorted(Comparator.comparing(
                        (PaymentTransaction t) -> t.getCreatedAt() == null ? Instant.EPOCH : t.getCreatedAt())
                        .reversed())
                .toList();
        if (attempts.isEmpty()) {
            if (typedIdProvided) {
                PaymobPaymentLookup lookup = lookupPaymobPayment(providerTransactionIdOverride);
                if (!orderId.equals(lookup.orderId())) {
                    return new RecheckResult(false, lookup.paymentStatus(),
                            "Paymob transaction " + lookup.providerTransactionId()
                                    + (lookup.orderId() == null ? " has no linked local order."
                                    : " is linked to order " + lookup.orderId() + ", not this order.")
                                    + " Open Orders → Payment verification to inspect the match. Nothing was changed.");
                }
                return new RecheckResult(false, lookup.paymentStatus(), lookup.message());
            }
            return new RecheckResult(false, null,
                    "No pending local payment attempt is linked to this order. This does not prove "
                            + "the customer has not paid. Open Orders → Payment verification and "
                            + "enter the Paymob transaction ID to find its actual payment and order.");
        }

        String typed = providerTransactionIdOverride == null ? null : providerTransactionIdOverride.trim();
        if (typed != null && !typed.isBlank()) {
            return recheckWithTypedId(orderId, attempts, normalisePaymobId(typed));
        }

        // Without a typed id this only ever writes what Paymob confirms — paid, or pending with its
        // transaction id — and never marks an attempt FAILED. It looks at every attempt, and an old
        // abandoned card try that Paymob calls failed must not fail an order whose instalment
        // payment is still settling. Failing an order (and releasing its promo code) takes an
        // admin naming the exact transaction.
        // The answer reported is the most important one across all attempts, not the last one
        // asked: a lookup that failed must not be hidden behind an older abandoned attempt's "not
        // found", nor a payment still settling behind it.
        RecheckResult best = null;
        for (PaymentTransaction tx : attempts) {
            GatewayLookup lookup = lookUpAtGateway(orderId, tx);
            RecheckResult result = lookup.reply() == null
                    ? new RecheckResult(false, tx.getStatus().name(), lookup.note(), lookup.failed())
                    : settleFromGateway(orderId, tx, lookup.reply(), false);
            transactionRepo.markGatewayChecked(tx.getId(), Instant.now());
            if (result.settled()) {
                return result;
            }
            if (best == null || importance(result) > importance(best)) {
                best = result;
            }
        }
        return best;
    }

    /** Could-not-ask outranks still-pending, which outranks not-paid or not-found. */
    private static int importance(RecheckResult result) {
        if (result.gatewayUnreachable()) return 3;
        if (PaymentStatus.PROCESSING.name().equals(result.status())) return 2;
        return 1;
    }

    /** What Paymob said about one attempt, or why we could not ask. */
    private record GatewayLookup(JsonNode reply, String note, boolean failed) {
        GatewayLookup(JsonNode reply, String note) {
            this(reply, note, false);
        }
    }

    /**
     * Finds an attempt's transaction at Paymob using only what we hold: the transaction id a
     * callback gave us, Paymob's order id (stored for every attempt at creation), or our own
     * reference. No hand-typed id needed — which is what lets the sweep settle a Tabby or Tamara
     * payment whose callbacks never reached us.
     */
    private GatewayLookup lookUpAtGateway(UUID orderId, PaymentTransaction tx) {
        PaymentProvider provider = providerFor(tx);
        try {
            if (tx.getPaymobTransactionId() != null) {
                JsonNode reply = paymobClient.getTransaction(provider.getSecretKey(), provider.getApiKey(),
                        provider.getBaseUrl(), String.valueOf(tx.getPaymobTransactionId()));
                // An instalment approval can settle as a separate capture under the same Paymob
                // order. A pending answer for the id we hold is therefore not the last word.
                if (!isSuccess(reply) && tx.getPaymobOrderId() != null) {
                    JsonNode byOrder = paymobClient.inquireTransaction(provider.getApiKey(),
                            provider.getBaseUrl(), tx.getPaymobOrderId(), null);
                    if (isSuccess(byOrder)) {
                        return new GatewayLookup(byOrder, null);
                    }
                }
                return new GatewayLookup(reply, null);
            }
            // By Paymob's order id when we have it — every attempt since intention creation stores it.
            // Our reference is asked only when we do not: Paymob files the reference we send as
            // merchant_order_id under a field it does not echo reliably, so asking by it on top of
            // the order id found nothing and doubled every lookup.
            JsonNode reply = paymobClient.inquireTransaction(provider.getApiKey(), provider.getBaseUrl(),
                    tx.getPaymobOrderId(), tx.getMerchantOrderId());
            if (reply == null) {
                return new GatewayLookup(null, "Paymob has no transaction under Paymob order "
                        + tx.getPaymobOrderId() + " or our reference " + tx.getMerchantOrderId()
                        + ", which normally means the shopper did not finish paying. If the Paymob "
                        + "dashboard shows a payment, enter its transaction id here.");
            }
            if (isSuccess(reply)) {
                log.warn("[RECHECK] Found paid Paymob transaction {} for order {} (attempt {}, Paymob "
                        + "order {}) without any callback having reached us", reply.path("id").asText(),
                        orderId, tx.getId(), tx.getPaymobOrderId());
            }
            return new GatewayLookup(reply, null);
        } catch (RuntimeException gatewayFailure) {
            // Not "the customer did not pay": we could not find out. Saying so is what separates a
            // credentials or outage problem from an abandoned checkout.
            log.warn("[RECHECK] Could not look up order {} (attempt {}) at Paymob: {}",
                    orderId, tx.getId(), gatewayFailure.getMessage());
            return new GatewayLookup(null, "Paymob did not answer the lookup: "
                    + gatewayFailure.getMessage(), true);
        }
    }

    /**
     * Applies Paymob's answer about one attempt, after proving the answer belongs to it.
     *
     * <p>Locks and re-reads the attempt first. Both replicas run the sweep and a webhook can land
     * at the same moment; whoever takes the row second finds it settled and publishes nothing, so
     * an order is marked paid — and dispatched — once.
     *
     * @param mayFail whether Paymob's answer may mark the attempt FAILED (only for an admin's
     *                typed transaction id); otherwise only paid and pending are written
     */
    private RecheckResult settleFromGateway(UUID orderId, PaymentTransaction tx, JsonNode reply,
                                            boolean mayFail) {
        String refusal = replyDoesNotBelong(tx, reply);
        if (refusal != null) {
            return new RecheckResult(false, tx.getStatus().name(), refusal);
        }
        if (isReversal(reply)) {
            log.warn("[RECHECK] Order {}: Paymob reports transaction {} as refunded or voided; not "
                    + "settling it", orderId, reply.path("id").asText());
            if (isSuccess(reply) && !isTerminal(tx.getStatus())) {
                recordReversal(tx, reply.path("id").asText(), "RECHECK");
            }
            return new RecheckResult(false, tx.getStatus().name(),
                    "Paymob shows this payment as refunded or voided. Nothing was changed.");
        }
        if (isAuthorisationOnly(reply)) {
            return new RecheckResult(false, tx.getStatus().name(),
                    "Paymob shows an authorization only; capture has not been confirmed. Nothing was changed.");
        }
        if (isSuccess(reply) && !isPaid(reply)) {
            return new RecheckResult(false, tx.getStatus().name(),
                    "Paymob has not confirmed a completed live payment. Nothing was changed.");
        }
        Long numericTxnId;
        try {
            numericTxnId = Long.valueOf(reply.path("id").asText());
        } catch (NumberFormatException e) {
            return new RecheckResult(false, tx.getStatus().name(),
                    "\"" + reply.path("id").asText() + "\" is not a Paymob transaction id.");
        }
        boolean success = isSuccess(reply);
        if (tx.getStatus() == PaymentStatus.FAILED && !success) {
            return new RecheckResult(false, tx.getStatus().name(), "Paymob has not confirmed a successful payment. Nothing was changed.");
        }
        boolean pending = reply.path("pending").asBoolean(false);
        if (success && !webhookMoneyMatchesTransaction(tx, reply)) {
            // Money was taken, just not the amount this order costs. Failing the order would hide a
            // captured payment behind "not paid"; a human decides, whoever asked.
            log.warn("[RECHECK] Order {}: Paymob transaction {} is paid but its amount or currency "
                    + "does not match attempt {}; left for a human", orderId, numericTxnId, tx.getId());
            return new RecheckResult(false, tx.getStatus().name(),
                    "Paymob shows a payment whose amount or currency does not match this order. "
                            + "Nothing was changed.");
        }
        if (!success && !pending && !mayFail) {
            return new RecheckResult(false, tx.getStatus().name(), "Paymob reports this attempt as not paid.");
        }
        if (!success && pending && tx.getStatus() == PaymentStatus.PROCESSING
                && numericTxnId.equals(tx.getPaymobTransactionId())) {
            // Nothing new: already recorded as pending under this id. No lock, no write.
            return new RecheckResult(false, tx.getStatus().name(), "Paymob still reports this payment as pending.");
        }

        entityManager.refresh(tx, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        boolean recoverFailed = mayFail && success && tx.getStatus() == PaymentStatus.FAILED;
        if (tx.getStatus() != PaymentStatus.PENDING && tx.getStatus() != PaymentStatus.PROCESSING && !recoverFailed) {
            // Settled by a webhook or the other replica while we were asking; they published.
            return new RecheckResult(tx.getStatus() == PaymentStatus.SUCCESS, tx.getStatus().name(),
                    tx.getStatus() == PaymentStatus.SUCCESS
                            ? "Paymob confirms this payment. The order has been settled."
                            : "This payment was settled as " + tx.getStatus() + " meanwhile.");
        }
        PaymentStatus before = tx.getStatus();
        applyWebhookToTransaction(tx, reply, numericTxnId);
        transactionRepo.saveAndFlush(tx);
        if (tx.getStatus() != before) {
            publishSettlementEvents(tx);
        }

        if (tx.getStatus() != before) {
            log.warn("[RECHECK] Order {} payment re-checked against Paymob — attempt {} is now {}",
                    orderId, tx.getId(), tx.getStatus());
        }
        String message = switch (tx.getStatus()) {
            case SUCCESS -> "Paymob confirms this payment. The order has been settled.";
            case PROCESSING -> "Paymob still reports this payment as pending.";
            case FAILED -> "Paymob reports this payment as failed"
                    + (tx.getFailureReason() == null ? "." : ": " + tx.getFailureReason());
            default -> "Paymob reports this payment as " + tx.getStatus() + ".";
        };
        return new RecheckResult(tx.getStatus() == PaymentStatus.SUCCESS, tx.getStatus().name(), message);
    }

    /**
     * An admin's re-check with a Paymob transaction id read off the dashboard. Always honoured —
     * even when a callback had already given us an id — and bound to whichever attempt it belongs
     * to, by Paymob's order id or our reference.
     */
    private RecheckResult recheckWithTypedId(UUID orderId, List<PaymentTransaction> attempts, String typed) {
        PaymentTransaction newest = attempts.get(0);
        PaymentProvider provider = providerFor(newest);
        JsonNode reply;
        try {
            reply = paymobClient.getTransaction(
                    provider.getSecretKey(), provider.getApiKey(), provider.getBaseUrl(), typed);
        } catch (RuntimeException gatewayFailure) {
            // An admin holding an id from Paymob's own dashboard needs to read what Paymob said —
            // "not found", "unauthorised" — to tell a wrong id from a credentials problem.
            log.error("[RECHECK] Paymob lookup failed for order {} / transaction {}",
                    orderId, typed, gatewayFailure);
            return new RecheckResult(false, newest.getStatus().name(),
                    "Paymob would not answer for transaction " + typed + ": " + gatewayFailure.getMessage());
        }
        // Fail closed: the typed transaction must name one of this order's attempts by Paymob's
        // order id or our reference. The money guard alone would let another customer's payment of
        // the same price settle this order.
        PaymentTransaction target = attempts.stream()
                .filter(t -> belongsByReference(t, reply))
                .findFirst()
                .orElse(null);
        if (target == null) {
            return new RecheckResult(false, newest.getStatus().name(),
                    "Paymob transaction " + typed + " does not name any payment attempt of this order "
                            + "(its Paymob order " + reply.path("order").path("id").asText("?")
                            + "). Nothing was changed.");
        }

        boolean failure = !isSuccess(reply) && !reply.path("pending").asBoolean(false);
        if (failure) {
            // A declined try is not proof the attempt failed: Unified Checkout lets the customer
            // retry under the same Paymob order, so a decline can sit beside an approval. Only a
            // decline that IS the transaction we hold, or one with nothing better under the order,
            // may fail it — otherwise pasting the wrong row off Paymob's order page fails an order
            // whose instalment payment is going through.
            boolean isOurs = target.getPaymobTransactionId() != null
                    && typed.equals(String.valueOf(target.getPaymobTransactionId()));
            if (!isOurs && target.getPaymobTransactionId() != null) {
                return new RecheckResult(false, target.getStatus().name(),
                        "Paymob transaction " + typed + " was declined, but this payment is recorded "
                                + "under transaction " + target.getPaymobTransactionId()
                                + ". Nothing was changed.");
            }
            if (!isOurs && target.getPaymobOrderId() != null) {
                JsonNode better;
                try {
                    better = paymobClient.inquireTransaction(provider.getApiKey(), provider.getBaseUrl(),
                            target.getPaymobOrderId(), null);
                } catch (RuntimeException e) {
                    return new RecheckResult(false, target.getStatus().name(),
                            "Paymob transaction " + typed + " was declined, and Paymob could not be asked "
                                    + "whether the order has another payment: " + e.getMessage()
                                    + ". Nothing was changed.", true);
                }
                if (better != null && (isSuccess(better) || better.path("pending").asBoolean(false))
                        && !typed.equals(better.path("id").asText())) {
                    return settleFromGateway(orderId, target, better, false);
                }
            }
        }
        return settleFromGateway(orderId, target, reply, true);
    }

    public record PaymobEvidence(String orderId, String merchantReference, String intentionId,
            String integrationId, String createdAt, String billingPhone, String billingEmail,
            String source, String platform, String gatewayBaseUrl, Boolean live) {}

    public record PaymobPaymentLookup(String providerTransactionId, UUID paymentTransactionId,
            UUID orderId, String orderStatus, String paymentStatus, boolean gatewayPaid,
            boolean canConfirm, long amountCents, String currency, String message, PaymobEvidence evidence) {
        public PaymobPaymentLookup(String providerTransactionId, UUID paymentTransactionId,
                UUID orderId, String orderStatus, String paymentStatus, boolean gatewayPaid,
                boolean canConfirm, long amountCents, String currency, String message) {
            this(providerTransactionId, paymentTransactionId, orderId, orderStatus, paymentStatus,
                    gatewayPaid, canConfirm, amountCents, currency, message, null);
        }
    }

    @Transactional(readOnly = true)
    public PaymobPaymentLookup lookupPaymobPayment(String transactionId) {
        String typed = normalisePaymobId(transactionId);
        PaymentTransaction known = transactionRepo.findByPaymobTransactionId(Long.valueOf(typed)).orElse(null);
        PaymentProvider provider = known == null
                ? providerRepo.findFirstByIsActiveTrue().orElseThrow(() -> new IllegalStateException("No active payment provider configured"))
                : providerFor(known);
        JsonNode reply = paymobClient.getTransaction(provider.getSecretKey(), provider.getApiKey(), provider.getBaseUrl(), typed);
        if (reply == null || !typed.equals(reply.path("id").asText())) {
            throw new IllegalStateException("Paymob did not return the requested transaction.");
        }
        if (known == null) known = findAttemptByGatewayReferences(reply);
        // Stricter than settling while the strict check is off: a human is about to act on this.
        boolean paid = isPaid(reply) && !reply.path("pending").asBoolean(false);
        var orders = orderRepoProvider.getIfAvailable();
        var order = known == null || known.getAppOrderId() == null || orders == null
                ? null : orders.findById(known.getAppOrderId()).orElse(null);
        boolean matches = known != null && known.getPurpose() == PaymentPurpose.ORDER
                && belongsByReference(known, reply) && webhookMoneyMatchesTransaction(known, reply);
        boolean confirmable = paid && matches && order != null
                && order.getStatus() == OrderStatus.PENDING_PAYMENT
                && List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING, PaymentStatus.FAILED, PaymentStatus.SUCCESS).contains(known.getStatus());
        String message = known == null ? "Paymob confirms the transaction details, but no payment attempt matches in this backend database. "
                + "Compare the Paymob order, merchant reference and integration below with the order and the production payment configuration. "
                + "This alone does not prove the payment belongs to another platform. Nothing was changed."
                : !matches ? "The payment references, amount or currency do not match the local order. Nothing was changed."
                : !paid ? "Paymob has not confirmed a completed, non-reversed payment. Nothing was changed."
                : order == null ? "Payment found, but no active local order exists. Manual review is required."
                : confirmable ? "Paymob confirms payment. Review the matched order below before confirming."
                : order.getStatus() == OrderStatus.PENDING_PAYMENT
                    ? "Paymob confirms payment, but the local payment status " + known.getStatus()
                        + " requires manual review. Nothing was changed."
                    : "Paymob confirms payment. This order is not awaiting payment; no confirmation is needed here.";
        return new PaymobPaymentLookup(typed, known == null ? null : known.getId(),
                known == null ? null : known.getAppOrderId(), order == null ? null : order.getStatus().name(),
                known == null ? null : known.getStatus().name(), paid, confirmable,
                reply.path("amount_cents").asLong(), reply.path("currency").asText(), message,
                gatewayEvidence(reply, provider.getBaseUrl()));
    }

    @Transactional
    public RecheckResult confirmPaymobPayment(String transactionId, UUID expectedOrderId) {
        PaymobPaymentLookup lookup = lookupPaymobPayment(transactionId);
        if (expectedOrderId == null || !expectedOrderId.equals(lookup.orderId())) {
            throw new IllegalArgumentException("This transaction does not belong to the reviewed order.");
        }
        if (!lookup.canConfirm()) {
            return new RecheckResult(false, lookup.paymentStatus(), lookup.message());
        }
        return recheckOrderPayment(expectedOrderId, lookup.providerTransactionId());
    }

    static String normalisePaymobId(String transactionId) {
        String typed = transactionId == null ? "" : transactionId.trim().replaceFirst("^#", "").trim();
        if (!typed.matches("[1-9][0-9]{0,17}")) {
            throw new IllegalArgumentException("Enter a valid numeric Paymob transaction ID.");
        }
        return typed;
    }

    static Long gatewayOrderId(JsonNode reply) {
        JsonNode order = reply.path("order");
        JsonNode value = order.isObject() ? order.path("id") : order;
        if (value.isMissingNode() || value.isNull()) value = reply.path("payment_key_claims").path("order_id");
        try { return value.isMissingNode() || value.isNull() ? null : Long.valueOf(value.asText()); }
        catch (NumberFormatException ignored) { return null; }
    }

    static String gatewayMerchantReference(JsonNode reply) {
        return firstNonBlank(reply.path("order").path("merchant_order_id").asText(null),
                reply.path("merchant_order_id").asText(null), reply.path("special_reference").asText(null),
                reply.path("payment_key_claims").path("extra").path("merchant_order_id").asText(null),
                reply.path("payment_key_claims").path("extra").path("creation_extras").path("merchant_order_id").asText(null));
    }

    private static String gatewayIntentionId(JsonNode reply) {
        return firstNonBlank(reply.path("intention_id").asText(null),
                reply.path("intention").isObject() ? reply.path("intention").path("id").asText(null)
                        : reply.path("intention").asText(null));
    }

    private static PaymobEvidence gatewayEvidence(JsonNode reply, String baseUrl) {
        JsonNode billing = reply.path("payment_key_claims").path("billing_data");
        JsonNode shipping = reply.path("order").path("shipping_data");
        Long orderId = gatewayOrderId(reply);
        return new PaymobEvidence(orderId == null ? null : orderId.toString(), gatewayMerchantReference(reply),
                gatewayIntentionId(reply), reply.path("integration_id").asText(null), reply.path("created_at").asText(null),
                firstNonBlank(billing.path("phone_number").asText(null), shipping.path("phone_number").asText(null)),
                firstNonBlank(billing.path("email").asText(null), shipping.path("email").asText(null)),
                firstNonBlank(reply.path("api_source").asText(null), reply.path("order").path("api_source").asText(null)),
                firstNonBlank(reply.path("payment_key_claims").path("extra").path("platform").asText(null),
                        reply.path("payment_key_claims").path("extra").path("creation_extras").path("platform").asText(null)), baseUrl,
                reply.hasNonNull("is_live") ? reply.path("is_live").asBoolean() : null);
    }

    private PaymentTransaction findAttemptByGatewayReferences(JsonNode reply) {
        Long orderId = gatewayOrderId(reply);
        PaymentTransaction found = orderId == null ? null : transactionRepo.findByPaymobOrderId(orderId).orElse(null);
        if (found != null) return found;
        String reference = gatewayMerchantReference(reply);
        found = reference == null ? null : transactionRepo.findByMerchantOrderId(reference).orElse(null);
        if (found != null) return found;
        String intentionId = gatewayIntentionId(reply);
        return intentionId == null ? null : transactionRepo.findByIntentionId(intentionId).orElse(null);
    }

    /** Why this reply must not be applied to this attempt, or null when it may be. */
    static String replyDoesNotBelong(PaymentTransaction tx, JsonNode reply) {
        String replyMoid = gatewayMerchantReference(reply);
        Long replyOrderId = gatewayOrderId(reply);
        if (belongsByReference(tx, reply)) {
            return null;
        }
        boolean moidConflict = replyMoid != null && tx.getMerchantOrderId() != null
                && !replyMoid.equals(tx.getMerchantOrderId());
        boolean orderConflict = replyOrderId != null && tx.getPaymobOrderId() != null
                && !replyOrderId.equals(tx.getPaymobOrderId());
        if (moidConflict || orderConflict) {
            return "That Paymob transaction belongs to a different order ("
                    + (replyMoid != null ? replyMoid : "Paymob order " + replyOrderId)
                    + "). Nothing was changed.";
        }
        return null;
    }

    /** True when Paymob's reply names this attempt by its Paymob order id or our reference. */
    static boolean belongsByReference(PaymentTransaction tx, JsonNode reply) {
        Long orderId = gatewayOrderId(reply);
        String reference = gatewayMerchantReference(reply);
        if (orderId != null && tx.getPaymobOrderId() != null && !orderId.equals(tx.getPaymobOrderId())) return false;
        boolean byOrderId = orderId != null && orderId.equals(tx.getPaymobOrderId());
        boolean byReference = reference != null && reference.equals(tx.getMerchantOrderId());
        // Intention is accepted only from the authenticated gateway query; callbacks still need
        // their signed Paymob order ID checked below before applying a successful outcome.
        boolean byIntention = gatewayIntentionId(reply) != null && gatewayIntentionId(reply).equals(tx.getIntentionId());
        return byOrderId || byReference || byIntention;
    }

    private static boolean isSuccess(JsonNode reply) {
        return reply != null && reply.path("success").asBoolean(false);
    }

    private static boolean isAuthorisationOnly(JsonNode reply) {
        return reply.path("is_auth").asBoolean(false)
                && !reply.path("is_capture").asBoolean(false)
                && !reply.path("is_captured").asBoolean(false);
    }

    /**
     * The one definition of "this money is ours", for the webhook, the sweep and the admin lookup.
     *
     * <p>Refunds, voids and authorizations never count. Pending and test mode count only under
     * {@code paymob.strict-paid-check}: no stored payload has confirmed either field yet, and a
     * wrong guess would leave genuine payments unsettled. A reply that does not mention
     * {@code is_live} is not refused, because neither the browser redirect nor Paymob's sample has it.
     */
    private boolean isPaid(JsonNode reply) {
        if (!isSuccess(reply) || isReversal(reply) || isAuthorisationOnly(reply)) {
            return false;
        }
        return !paymobProperties.isStrictPaidCheck()
                || (!reply.path("pending").asBoolean(false) && reply.path("is_live").asBoolean(true));
    }

    /** A refund or void, or a payment since refunded or voided: never grounds to mark an order paid. */
    private static boolean isReversal(JsonNode reply) {
        return reply.path("is_refund").asBoolean(false) || reply.path("is_void").asBoolean(false)
                || reply.path("is_refunded").asBoolean(false) || reply.path("is_voided").asBoolean(false);
    }

    private PaymentProvider providerFor(PaymentTransaction tx) {
        PaymentProvider provider = tx.getMethodConfig() != null
                ? tx.getMethodConfig().getProvider()
                : providerRepo.findFirstByIsActiveTrue().orElse(null);
        if (provider == null) {
            throw new IllegalStateException("No payment provider configured for this transaction");
        }
        return provider;
    }

    /**
     * Outcome of a re-check: what the gateway said, in words an admin can act on.
     *
     * @param gatewayUnreachable true when Paymob could not be asked at all (refused credentials,
     *                           outage) — as opposed to Paymob answering that nothing was paid
     */
    public record RecheckResult(boolean settled, String status, String message, boolean gatewayUnreachable) {
        public RecheckResult(boolean settled, String status, String message) {
            this(settled, status, message, false);
        }
    }

    /**
     * Publishes the events a settled (or failed) payment must trigger — the order's paid path,
     * or a courier fee's own module event.
     *
     * <p>Shared by the webhook and by the admin re-check on purpose. A recovery path that decided
     * for itself what "paid" means would drift from the real one, and the drift would only show up
     * as an order that is marked paid but never dispatched, or dispatched twice.
     */
    private void publishSettlementEvents(PaymentTransaction transaction) {
        boolean isRefundCourierFee = transaction.getPurpose() == PaymentPurpose.COURIER_RETURN_FEE;
        boolean isRepairCourierFee = transaction.getPurpose() == PaymentPurpose.REPAIR_COURIER_FEE;
        boolean isSellCourierFee = transaction.getPurpose() == PaymentPurpose.SELL_COURIER_FEE;
        boolean isCourierFee = isRefundCourierFee || isRepairCourierFee || isSellCourierFee;
        if (transaction.getStatus() == PaymentStatus.SUCCESS) {
            if (isRefundCourierFee) {
                log.info("[WEBHOOK] Courier return fee paid for refund {}. Publishing CourierFeePaidEvent.",
                        transaction.getRefundRequestId());
                eventPublisher.publishEvent(new CourierFeePaidEvent(
                        transaction.getRefundRequestId(), transaction.getId(),
                        transaction.getAmount(), transaction.getCurrency()));
            } else if (isRepairCourierFee) {
                log.info("[WEBHOOK] Repair courier fee paid for repair {}. Publishing RepairCourierFeePaidEvent.",
                        transaction.getRepairId());
                eventPublisher.publishEvent(new RepairCourierFeePaidEvent(
                        transaction.getRepairId(), transaction.getId(),
                        transaction.getAmount(), transaction.getCurrency()));
            } else if (isSellCourierFee) {
                log.info("[WEBHOOK] Sell courier fee paid for sell request {}. Publishing SellCourierFeePaidEvent.",
                        transaction.getSellRequestId());
                eventPublisher.publishEvent(new SellCourierFeePaidEvent(
                        transaction.getSellRequestId(), transaction.getId(),
                        transaction.getAmount(), transaction.getCurrency()));
            } else {
                log.info("[WEBHOOK] SUCCESS! Publishing PaymentSucceededEvent.");
                eventPublisher.publishEvent(new PaymentSucceededEvent(transaction.getAppOrderId(), transaction.getId()));
            }
        } else if (transaction.getStatus() == PaymentStatus.FAILED
                || transaction.getStatus() == PaymentStatus.CANCELLED) {
            if (isCourierFee) {
                // No order to fail — the refund/repair/sell request simply stays fee-pending so
                // the customer can retry the fee payment or switch to the free option.
                log.info("[WEBHOOK] Courier fee charge {} for {}.", transaction.getStatus(),
                        isRepairCourierFee ? "repair " + transaction.getRepairId()
                                : isSellCourierFee ? "sell request " + transaction.getSellRequestId()
                                : "refund " + transaction.getRefundRequestId());
            } else {
                log.info("[WEBHOOK] FAILED/CANCELLED. Publishing PaymentFailedEvent.");
                eventPublisher.publishEvent(new PaymentFailedEvent(
                        transaction.getAppOrderId(),
                        transaction.getId(),
                        transaction.getFailureReason()));
            }
        }
    }

    /**
     * The outcome a webhook reports, as a short stable token for the idempotency key:
     * {@code success}, {@code pending} or {@code failed}. Mirrors exactly how
     * {@link #applyWebhookToTransaction} reads the same two flags, so the key changes precisely
     * when the resulting status would.
     */
    static String webhookOutcome(JsonNode obj) {
        boolean success = obj.has("success") && obj.get("success").asBoolean();
        if (success) return "success";
        boolean pending = obj.has("pending") && obj.get("pending").asBoolean();
        return pending ? "pending" : "failed";
    }

    /**
     * INSERT-first idempotency guard. Attempts to claim {@code eventKey} in the
     * processed-events ledger. Returns {@code true} if the claim succeeded (this
     * is the first time we see the event), {@code false} if the row already
     * exists — i.e. the event is a duplicate/replay and must be skipped.
     *
     * The claim lives in the caller's transaction, so two concurrently-delivered copies
     * serialize on it and a failed delivery rolls its claim back for Paymob's retry.
     */
    private boolean reserveEventKey(String eventKey) {
        return processedWebhookEventRepo.claim(UUID.randomUUID(), eventKey, Instant.now()) == 1;
    }

    /**
     * What is kept of a delivery that failed its signature. Anyone can post here, so the body itself
     * stays out of the audit table: a hash still identifies a repeat, and these rows age out after
     * {@code webhook.rejected-retention-days}, unlike the genuine ones.
     */
    private String rejectedDelivery(String rawPayload, String sourceIp) {
        ObjectNode summary = objectMapper.createObjectNode();
        summary.put("rejected", true);
        summary.put("sha256", PaymobHmacValidator.sha256Hex(rawPayload));
        summary.put("bytes", rawPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        summary.put("source", sourceIp);
        return summary.toString();
    }

    private void saveWebhookEvent(PaymentProvider provider, PaymentTransaction tx, String txnId, boolean hmac, String payload, String error) {
        PaymentWebhookEvent event = new PaymentWebhookEvent();
        event.setProvider(provider);
        event.setTransaction(tx);
        event.setProviderTxnId(txnId);
        event.setHmacValid(hmac);
        event.setPayload(payload);
        event.setError(error);
        event.setProcessed(error == null);
        event.setProcessedAt(Instant.now());
        webhookEventRepo.save(event);
    }

    /** {@code order.id}, the one identifier of a Paymob order that its HMAC covers. */
    private static Long signedOrderId(JsonNode obj) {
        return obj.path("order").isObject() && obj.path("order").hasNonNull("id")
                ? obj.path("order").path("id").asLong() : null;
    }

    private PaymentTransaction resolveTransactionFromPayload(JsonNode root) {
        JsonNode obj = root.has("obj") ? root.get("obj") : root;
        PaymentTransaction found = findAttemptByGatewayReferences(obj);
        if (found == null) {
            String intentionId = root.path("intention_id").asText(null);
            found = intentionId == null ? null : transactionRepo.findByIntentionId(intentionId).orElse(null);
        }
        Long signedOrderId = signedOrderId(obj);
        if (found != null && found.getPaymobOrderId() != null && signedOrderId != null
                && !found.getPaymobOrderId().equals(signedOrderId)) return null;
        if (found != null && (found.getPaymobOrderId() == null || signedOrderId == null)) {
            // Merchant/extra/intention references are not in Paymob's HMAC. For a legacy
            // attempt with no saved gateway order, prove the reference through the gateway
            // rather than allowing one signed payment to be pointed at another same-price order.
            PaymentProvider provider = providerFor(found);
            JsonNode authoritative = paymobClient.getTransaction(provider.getSecretKey(), provider.getApiKey(),
                    provider.getBaseUrl(), obj.path("id").asText());
            if (authoritative == null || !obj.path("id").asText().equals(authoritative.path("id").asText())
                    || (signedOrderId != null && !signedOrderId.equals(gatewayOrderId(authoritative)))
                    || !belongsByReference(found, authoritative)) return null;
        }
        return found;
    }

    /**
     * Whether a callback's money matches the transaction it claims to settle.
     *
     * <p>This is the check that makes the signature mean what it appears to mean. Paymob's HMAC
     * covers {@code amount_cents}, {@code currency} and {@code order.id} — but NOT
     * {@code order.merchant_order_id}, which is the field
     * {@link #resolveTransactionFromPayload} uses first to decide WHICH of our transactions the
     * callback belongs to. A signature therefore proves the numbers in the payload are Paymob's;
     * it proves nothing about which of our rows they apply to.
     *
     * <p>Without this comparison, a genuine signed callback for a small payment can be re-pointed
     * at any other transaction by editing that one unsigned field, and the larger transaction is
     * marked SUCCESS on the strength of the smaller one's money. Comparing the amount and currency
     * closes the gap without needing the signature to change: a callback carrying 100 cents can
     * only ever settle a transaction that is owed 100 cents.
     *
     * <p>Absent fields are treated as a mismatch. A callback that does not say what it paid is not
     * evidence that anything was paid.
     */
    private boolean webhookMoneyMatchesTransaction(PaymentTransaction tx, JsonNode obj) {
        if (tx.getAmountCents() == null) {
            log.error("[PAYMENT] Transaction {} has no amountCents; refusing to settle it from a webhook",
                    tx.getId());
            return false;
        }
        if (!obj.hasNonNull("amount_cents")) {
            log.error("[PAYMENT] Webhook for transaction {} carries no amount_cents", tx.getId());
            return false;
        }
        long payloadCents = obj.get("amount_cents").asLong(-1L);
        if (payloadCents != tx.getAmountCents()) {
            log.error("[PAYMENT] REJECTED webhook for transaction {}: payload says {} cents, "
                            + "transaction is {} cents. A signed callback for one payment cannot "
                            + "settle a different one — merchant_order_id is not covered by the HMAC.",
                    tx.getId(), payloadCents, tx.getAmountCents());
            return false;
        }
        String payloadCurrency = obj.hasNonNull("currency") ? obj.get("currency").asText() : null;
        if (payloadCurrency == null || !payloadCurrency.equalsIgnoreCase(tx.getCurrency())) {
            log.error("[PAYMENT] REJECTED webhook for transaction {}: payload currency {} != {}",
                    tx.getId(), payloadCurrency, tx.getCurrency());
            return false;
        }
        return true;
    }

    /**
     * Remember which card paid, for the customer's order page. Paymob's {@code source_data.pan}
     * arrives already masked (e.g. {@code 512345xxxxxx1234}); only its last four digits and the
     * brand ({@code sub_type}) are stored — never anything resembling a full PAN. Failure
     * callbacks carry it too, which is fine: the display joins through a SUCCESS transaction.
     */
    private void captureCardIdentity(PaymentTransaction tx, JsonNode obj) {
        JsonNode src = obj.path("source_data");
        if (src.isMissingNode() || src.isNull()) return;
        String pan = src.path("pan").asText("");
        String digits = pan.replaceAll("\\D", "");
        if (digits.length() >= 4) {
            tx.setCardLast4(digits.substring(digits.length() - 4));
        }
        String brand = src.path("sub_type").asText("");
        if (!brand.isBlank()) {
            tx.setCardBrand(brand.length() > 32 ? brand.substring(0, 32) : brand);
        }
    }

    private void applyWebhookToTransaction(PaymentTransaction tx, JsonNode obj, Long paymobTxnId) {
        boolean success = obj.has("success") && obj.get("success").asBoolean();
        if (success && !isPaid(obj)) {
            // Not paid, and not declined either, so it must not reach the FAILED branch below.
            return;
        }
        tx.setPaymobTransactionId(paymobTxnId);

        // A successful callback moves money, so it is the one that must prove it belongs here.
        // A failure or pending callback is applied as-is: refusing to record a failure would leave
        // the transaction stuck PENDING, and marking a payment FAILED costs nobody anything.
        Long signedOrderId = gatewayOrderId(obj);
        boolean gatewayOrderConflicts = tx.getPaymobOrderId() != null && signedOrderId != null
                && !tx.getPaymobOrderId().equals(signedOrderId);
        if (success && (gatewayOrderConflicts || !webhookMoneyMatchesTransaction(tx, obj))) {
            tx.setStatus(PaymentStatus.FAILED);
            tx.setFailureReason("Rejected: callback amount/currency did not match this transaction");
            return;
        }
        // Only after the callback has proven it belongs to THIS transaction — a rejected
        // mismatched callback must not stamp another payment's card onto it.
        captureCardIdentity(tx, obj);
        boolean pending = obj.has("pending") && obj.get("pending").asBoolean();

        if (success) {
            tx.setStatus(PaymentStatus.SUCCESS);
            tx.setFailureReason(null);
            tx.setFailureCode(null);
        } else if (pending) {
            tx.setStatus(PaymentStatus.PROCESSING);
        } else {
            tx.setStatus(PaymentStatus.FAILED);
            if (obj.has("data") && obj.get("data").has("message")) {
                tx.setFailureReason(obj.get("data").get("message").asText());
            }
            // The code is what makes a stall diagnosable. The message beside it is free English
            // the gateway can reword at any time; matching on that would break silently and take
            // the customer-facing explanation with it.
            JsonNode data = obj.path("data");
            String code = data.hasNonNull("txn_response_code") ? data.get("txn_response_code").asText()
                    : data.hasNonNull("acq_response_code") ? data.get("acq_response_code").asText()
                    : null;
            if (code != null && !code.isBlank()) {
                tx.setFailureCode(code.trim());
            }
        }
    }

    // =========================================================================
    // Refunds
    // =========================================================================

    /**
     * {@link #initiateRefund} for a refund a staff member asked for, which also goes in the activity
     * history. The automatic refunds (after a cancellation, by the reconciler) call
     * {@link #initiateRefund} directly and are not recorded as anyone's action.
     */
    public RefundResponse initiateStaffRefund(RefundRequest req) {
        RefundResponse refund = initiateRefund(req);
        if (activity != null && refund != null) {
            try {
                UUID orderId = refund.getTransactionId() == null ? null
                        : transactionRepo.findById(refund.getTransactionId())
                                .map(com.buyology.ecommerce.payment.domain.PaymentTransaction::getAppOrderId).orElse(null);
                if (orderId != null) {
                    activity.record(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_REFUND,
                            com.buyology.ecommerce.activity.service.ActivityActions.ORDER, orderId,
                            orderId.toString().substring(0, 8), null,
                            com.buyology.ecommerce.activity.service.ActivityChanges.of().set("amount",
                                    com.buyology.ecommerce.activity.service.ActivityChanges.amount(refund.getAmount(), refund.getCurrency())),
                            req.getReason());
                }
            } catch (Exception e) {
                log.warn("Refund {} not recorded in the activity history: {}", refund.getId(), e.getClass().getSimpleName());
            }
        }
        return refund;
    }

    /**
     * Refunds a payment.
     *
     * <p>Deliberately NOT @Transactional. It is orchestration over three steps that must not share
     * one: claim the refund and commit it, call the gateway holding no transaction and no database
     * connection at all, then record the outcome. Wrapping the whole thing again would put an HTTP
     * call back inside a transaction — which is what made a rollback able to erase a refund that
     * had already taken the customer's money.
     */
    public RefundResponse initiateRefund(RefundRequest req) {
        // Locks the transaction, re-checks the refundable balance and writes the PENDING claim, in
        // one transaction that commits before we go anywhere near the gateway. It returns plain
        // values rather than entities because everything below runs with no session open.
        RefundClaimStore.RefundClaim claim = refundClaimStore.lockCheckAndClaim(req);

        String providerRefundId;
        try {
            providerRefundId = paymobClient.refund(
                    claim.secretKey(), claim.baseUrl(), claim.paymobTransactionId(), claim.refundCents());
        } catch (RuntimeException e) {
            // The gateway said no, or said nothing. Only a definite refusal may release the claim;
            // an ambiguous failure has to keep it, because the money may be gone.
            refundClaimStore.releaseOrFailClaim(claim.refundId(), e);
            throw e;
        }

        PaymentRefund refund = refundClaimStore.settleClaim(claim.refundId(), providerRefundId);
        return toRefundResponse(refund, claim.transactionId());
    }

    // =========================================================================
    // Queries & Mappers
    // =========================================================================

    public TransactionResponse getTransaction(UUID transactionId) {
        PaymentTransaction tx = transactionRepo.findById(transactionId).orElseThrow();
        // tx.customerId is an auth_credentials.id; resolve to its owner and verify it's the caller.
        requireOwnsByCredentialId(tx.getCustomerId());
        return toTransactionResponse(tx);
    }

    public List<TransactionResponse> getTransactionsByOrder(UUID appOrderId) {
        List<PaymentTransaction> txs = transactionRepo.findAllByAppOrderId(appOrderId);
        // Enforce ownership: a customer may only read their own order's transactions.
        txs.forEach(tx -> requireOwnsByCredentialId(tx.getCustomerId()));
        return txs.stream().map(this::toTransactionResponse).toList();
    }

    /**
     * Resolve a transaction by its Paymob order id (the {@code order} param on the
     * redirect). Unlike {@link #getTransaction}, this performs NO ownership check —
     * it is only reachable from the HMAC-authenticated redirect-confirm flow, where
     * the shopper may have no valid session. The caller MUST verify the redirect HMAC
     * before invoking this (see {@link #verifyRedirectHmac}). Returns {@code null}
     * when the id is absent/non-numeric or no transaction matches.
     */
    @Transactional(readOnly = true)
    public TransactionResponse resolveByPaymobOrder(String paymobOrderId) {
        if (paymobOrderId == null || paymobOrderId.isBlank()) return null;
        try {
            Long poid = Long.valueOf(paymobOrderId.trim());
            return transactionRepo.findByPaymobOrderId(poid)
                    .map(this::toTransactionResponse)
                    .orElse(null);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Verify a Paymob redirect HMAC against the active provider's secret, using the
     * already-reconstructed webhook-shaped payload. Lets the redirect-confirm flow
     * gate transaction disclosure on a valid signature, so an attacker can't read an
     * order's status by guessing a Paymob order id with a bogus HMAC.
     */
    public boolean verifyRedirectHmac(String payload, String receivedHmac) {
        PaymentProvider provider = providerRepo.findFirstByIsActiveTrue().orElse(null);
        if (provider == null) return false;
        return validateHmac(payload, receivedHmac, provider.getHmacSecret());
    }

    private String buildOrderMetadata(InitiatePaymentRequest req) {
        try {
            ObjectNode meta = objectMapper.createObjectNode();
            if (req.getAddressId() != null) meta.put("addressId", req.getAddressId().toString());
            if (req.getPickupStoreId() != null) meta.put("pickupStoreId", req.getPickupStoreId().toString());
            if (req.getShippingFee() != null) meta.put("shippingFee", req.getShippingFee().toPlainString());
            if (req.getDeliveryMethod() != null) meta.put("deliveryMethod", req.getDeliveryMethod());
            return objectMapper.writeValueAsString(meta);
        } catch (Exception e) { return null; }
    }

    /**
     * Billing details for Paymob's hosted page, filled from the best source available.
     *
     * Precedence per field: what the client explicitly sent, then the saved address it named,
     * then <b>the order's own address snapshot</b>, then a non-blank placeholder. Paymob rejects
     * nulls outright ("This field may not be null"), so every field is coalesced — but a
     * placeholder is a last resort, not a default: the order snapshot means a customer who
     * checked out to a real address sees that address on the payment page, which is also what
     * their card issuer checks it against.
     *
     * {@code addressLine2} maps to {@code apartment} because that is what it holds in this
     * product — flat/villa/floor detail typed on the second line of the address form. Paymob's
     * separate floor/building fields have no counterpart in our address model, so they stay
     * placeholders unless a client sends them.
     */
    private ObjectNode buildBillingData(InitiatePaymentRequest req, UserAddress address,
                                        com.buyology.ecommerce.order.domain.Order order,
                                        String payerEmail) {
        String billingName = req.getBillingName();
        if ((billingName == null || billingName.isBlank()) && order != null) {
            billingName = ((order.getRecipientFirstName() == null ? "" : order.getRecipientFirstName())
                    + " " + (order.getRecipientLastName() == null ? "" : order.getRecipientLastName())).trim();
        }
        String[] nameParts = (billingName != null && !billingName.isBlank())
                ? billingName.split(" ", 2) : new String[]{"NA", "NA"};

        String addrPhone   = address != null ? address.getPhoneNumber() : null;
        String addrStreet  = address != null ? address.getAddressLine1() : null;
        String addrLine2   = address != null ? address.getAddressLine2() : null;
        String addrCity    = address != null ? address.getCity() : null;
        String addrState   = address != null ? address.getState() : null;
        String addrPostal  = address != null ? address.getPostalCode() : null;
        String addrCountry = address != null ? address.getCountry() : null;

        String ordPhone   = order != null ? order.getRecipientPhone() : null;
        String ordStreet  = order != null ? order.getAddressLine1() : null;
        String ordLine2   = order != null ? order.getAddressLine2() : null;
        String ordCity    = order != null ? order.getCity() : null;
        String ordState   = order != null ? order.getState() : null;
        String ordPostal  = order != null ? order.getPostalCode() : null;
        String ordCountry = order != null ? order.getCountry() : null;

        ObjectNode n = objectMapper.createObjectNode();
        n.put("first_name", coalesce(nameParts[0], "NA"));
        n.put("last_name", coalesce(nameParts.length > 1 ? nameParts[1] : null, "NA"));
        n.put("phone_number", coalesce(req.getCustomerPhone(), addrPhone, ordPhone, "NA"));
        n.put("apartment", coalesce(req.getBillingApartment(), addrLine2, ordLine2, "NA"));
        n.put("floor", coalesce(req.getBillingFloor(), "NA"));
        n.put("street", coalesce(req.getBillingStreet(), addrStreet, ordStreet, "NA"));
        n.put("building", coalesce(req.getBillingBuilding(), "NA"));
        n.put("city", coalesce(req.getBillingCity(), addrCity, ordCity, "NA"));
        n.put("country", coalesce(req.getBillingCountry(), addrCountry, ordCountry, "AE"));
        n.put("state", coalesce(req.getBillingState(), addrState, ordState, addrCity, ordCity, "NA"));
        n.put("postal_code", coalesce(req.getBillingPostalCode(), addrPostal, ordPostal, "NA"));
        n.put("email", coalesce(payerEmail, req.getCustomerEmail(), "NA"));
        return n;
    }

    /** First non-null, non-blank value; falls back to "NA" so Paymob never receives null. */
    private static String coalesce(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return "NA";
    }

    private PaymentInitiatedResponse buildInitiatedResponse(PaymentTransaction tx, String clientSecret, String checkoutUrl) {
        PaymentInitiatedResponse res = new PaymentInitiatedResponse();
        res.setTransactionId(tx.getId());
        res.setMethodType(tx.getMethodType());
        res.setAmount(tx.getAmount());
        res.setCurrency(tx.getCurrency());
        res.setClientSecret(clientSecret);
        res.setCheckoutUrl(checkoutUrl);
        return res;
    }

    private boolean validateHmac(String rawPayload, String receivedHmac, String hmacSecret) {
        return PaymobHmacValidator.validate(rawPayload, receivedHmac, hmacSecret);
    }

    private boolean isTerminal(PaymentStatus status) {
        return status == PaymentStatus.SUCCESS || status == PaymentStatus.FAILED || status == PaymentStatus.CANCELLED 
                || status == PaymentStatus.REFUNDED || status == PaymentStatus.PARTIALLY_REFUNDED;
    }

    private TransactionResponse toTransactionResponse(PaymentTransaction tx) {
        TransactionResponse res = new TransactionResponse();
        res.setId(tx.getId());
        res.setAppOrderId(tx.getAppOrderId());
        res.setMethodType(tx.getMethodType());
        res.setAmount(tx.getAmount());
        res.setAmountCents(tx.getAmountCents());
        res.setCurrency(tx.getCurrency());
        res.setStatus(tx.getStatus());
        res.setPaymobTransactionId(tx.getPaymobTransactionId() != null ? tx.getPaymobTransactionId().toString() : null);
        res.setFailureReason(tx.getFailureReason());
        res.setFailureCode(tx.getFailureCode());
        res.setCardLast4(tx.getCardLast4());
        res.setCardBrand(tx.getCardBrand());
        res.setCreatedAt(tx.getCreatedAt());
        res.setUpdatedAt(tx.getUpdatedAt());
        return res;
    }

    private RefundResponse toRefundResponse(PaymentRefund refund) {
        return toRefundResponse(refund, refund.getTransaction().getId());
    }

    /**
     * Maps a refund whose transaction id is already known.
     *
     * <p>{@code PaymentRefund.transaction} is LAZY, and {@link #initiateRefund} maps its result
     * after every transaction has closed — reading the association there would throw rather than
     * return a response.
     */
    private RefundResponse toRefundResponse(PaymentRefund refund, java.util.UUID transactionId) {
        RefundResponse res = new RefundResponse();
        res.setId(refund.getId());
        res.setTransactionId(transactionId);
        res.setAmount(refund.getAmount());
        res.setAmountCents(refund.getAmountCents());
        res.setCurrency(refund.getCurrency());
        res.setStatus(refund.getStatus());
        res.setReason(refund.getReason());
        res.setProviderRefundId(refund.getProviderRefundId());
        res.setRefundedBy(refund.getRefundedBy());
        res.setCreatedAt(refund.getCreatedAt());
        return res;
    }
}
