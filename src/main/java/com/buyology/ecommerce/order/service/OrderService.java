package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.domain.CartPriceChangedException;
import com.buyology.ecommerce.cart.service.CartLinePricing;
import com.buyology.ecommerce.product.domain.InsufficientStockException;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductMediaRepository;
import com.buyology.ecommerce.product.domain.ProductMedia;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreLocation;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.order.dto.BuyNowOrderRequest;
import com.buyology.ecommerce.common.outbox.OutboxEvent;
import com.buyology.ecommerce.common.outbox.OutboxEventRepository;
import com.buyology.ecommerce.promo.dto.ValidatePromoCodeResponse;
import com.buyology.ecommerce.promo.service.PromoCodeService;
import com.buyology.ecommerce.courier.CourierOrderRequest;
import com.buyology.ecommerce.courier.CourierServiceClient;
import com.buyology.ecommerce.courier.DeliveryRabbitMQConfig;
import com.buyology.ecommerce.courier.messaging.event.OrderCancelledEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.store.repository.StoreLocationRepository;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.OrderTrackingEvent;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.dto.*;
import com.buyology.ecommerce.order.event.OrderPackagingEvent;
import com.buyology.ecommerce.order.event.OrderPaidEvent;
import com.buyology.ecommerce.order.event.PaymentSucceededEvent;
import com.buyology.ecommerce.order.event.PaymentFailedEvent;
import com.buyology.ecommerce.order.exception.OrderNotFoundException;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.order.repository.OrderTrackingEventRepository;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.buyology.ecommerce.user.domain.UserAddress;
import com.buyology.ecommerce.user.repository.UserAddressRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class OrderService {

    /** Order contact requires a number, without requiring SMS verification. */
    static void requireCustomerPhone(UserProfiles profile) {
        if (profile.getPhoneNumber() == null || profile.getPhoneNumber().isBlank()) {
            throw new IllegalStateException("Please enter your phone number before placing an order.");
        }
    }

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final UUID SYSTEM_ACTOR_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final double THIRTY_MIN_RADIUS_KM = com.buyology.ecommerce.store.service.ExpressDeliveryRadius.KM;

    // Delivery pricing lives in DeliveryFeePolicy — the cart reads the same bean, so the fee quoted
    // while shopping cannot drift from the fee charged at checkout.
    private static final String BASE_CURRENCY = "AED";

    /**
     * The store the order emails link to: app.web-base-url (WEB_BASE_URL), as every other email. It was a
     * constant, https://buyology.online, so "Track your order" ignored the setting.
     */
    @org.springframework.beans.factory.annotation.Value("${app.web-base-url:https://buyology.online}")
    private String storefrontUrl = "https://buyology.online";

    /** {@link #storefrontUrl} without a trailing slash, or the old address when the setting is blank. */
    private String storefrontBase() {
        String base = storefrontUrl == null || storefrontUrl.isBlank() ? "https://buyology.online" : storefrontUrl.trim();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private final OrderRepository orderRepo;
    private final OrderTrackingEventRepository trackingRepo;
    private final CartRepository cartRepo;
    private final CartItemRepository cartItemRepo;
    private final CartItemSpecSelectionRepository cartItemSpecSelectionRepo;
    private final UserAddressRepository addressRepo;
    private final PaymentTransactionRepository paymentTransactionRepo;
    private final StoreLocationRepository storeLocationRepo;
    private final StoreProductRepository storeProductRepo;
    private final StoreProductVariantRepository storeProductVariantRepo;
    private final com.buyology.ecommerce.product.repository.ProductRepository productRepository;
    /** See the note at the product-stock guard in createOrder. Defaults to off. */
    private final boolean enforceProductStock;

    /**
     * Whether 30-minute delivery may be offered at all. Off.
     *
     * <p>A switch rather than deleted machinery: the enum, the stored values, the courier's EXPRESS
     * order list and its GPS tracking all have to keep working for orders already placed, so turning
     * the offer off and ripping the concept out are different jobs. Flipping this back on is a
     * restart, not a release.
     */
    private final boolean expressEnabled;
    /** Whether an order may be settled in cash at handover, and up to what size. Off by default. */
    private final CashOnDeliveryPolicy cashOnDeliveryPolicy;
    /** The tax added on top of goods and delivery. Shared with the cart so the two totals agree. */
    private final VatPolicy vatPolicy;
    private final ProductTranslationRepository productTranslationRepository;
    private final ProductMediaRepository productMediaRepository;
    private final UserProfilesRepository userProfileRepo;
    private final com.buyology.ecommerce.user.repository.UserRepository userRepo;
    private final com.buyology.ecommerce.user.service.AccountStatusValidator accountStatusValidator;
    private final CurrencyExchangeService currencyExchangeService;
    private final DeliveryFeePolicy deliveryFeePolicy;
    private final ObjectMapper objectMapper;
    private final CourierServiceClient courierServiceClient;
    private final SimpMessagingTemplate messagingTemplate;
    private final ContaboObjectService contaboObjectService;
    private final OutboxEventRepository outboxEventRepository;
    private final PromoCodeService promoCodeService;
    private final com.buyology.ecommerce.notification.service.PushNotificationService pushService;
    private final com.buyology.ecommerce.supplier.repository.SupplierRepository supplierRepository;
    private final com.buyology.ecommerce.role.repository.UserRoleRepository userRoleRepository;
    private final com.buyology.ecommerce.courier.profile.repository.CourierProfileRepository courierProfileRepository;
    private final com.buyology.ecommerce.common.service.EmailService emailService;
    private final com.buyology.ecommerce.auth.repository.AuthCredentialRepository authCredentialRepository;
    // Lazy provider avoids a construction-time cycle (PaymentService publishes the events this service listens to).
    private final org.springframework.beans.factory.ObjectProvider<com.buyology.ecommerce.payment.service.PaymentService> paymentServiceProvider;
    private final com.buyology.ecommerce.membership.service.CreditReturnService creditReturnService;
    /**
     * This bean, through its proxy. Needed because {@link #applyCancellationSideEffects} runs after
     * the cancellation has committed and must open a transaction of its own — a plain {@code this.}
     * call would bypass the proxy, and with it the propagation that makes those writes land.
     */
    private final org.springframework.beans.factory.ObjectProvider<OrderService> selfProvider;
    /** Plain injection, NOT selfProvider: this one is meant to join the caller's transaction. */
    private final com.buyology.ecommerce.store.service.StockReservationService stockReservationService;
    private final com.buyology.ecommerce.quiqup.service.QuiqupCancelService quiqupCancelService;
    private final com.buyology.ecommerce.cart.service.CartCheckoutCleanupService cartCheckoutCleanupService;
    private final com.buyology.ecommerce.payment.service.PaymentAnomalyService paymentAnomalyService;
    private final com.buyology.ecommerce.payment.service.PaidAmountPolicy paidAmountPolicy;
    private final com.buyology.ecommerce.payment.repository.PaymentAnomalyRepository paymentAnomalyRepo;
    /** Publishes OrderPaidEvent so downstream integrations (ERPNext) stay decoupled from this service. */
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final com.buyology.ecommerce.warranty.service.OrderWarrantyReader orderWarrantyReader;

    /**
     * Only for {@link #getFreshOrderForAdmin}. Field-injected so the constructor, which a dozen
     * tests call directly, keeps its shape.
     */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** The activity history; absent in narrow test contexts, where nothing is recorded. */
    private com.buyology.ecommerce.activity.service.ActivityService activity;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setActivityService(com.buyology.ecommerce.activity.service.ActivityService activity) {
        this.activity = activity;
    }

    /**
     * One entry in the activity history for a staff change to an order. Labelled as the dashboard
     * shows an order (the first 8 characters of its id), with the store its items come from.
     */
    private void recordActivity(String action, UUID orderId, Order order,
                                com.buyology.ecommerce.activity.service.ActivityChanges changes, String note) {
        recordActivity(action, orderId, activityStoreOf(order), changes, note);
    }

    private void recordActivity(String action, UUID orderId, UUID storeId,
                                com.buyology.ecommerce.activity.service.ActivityChanges changes, String note) {
        if (activity == null || orderId == null) return;
        activity.record(action, com.buyology.ecommerce.activity.service.ActivityActions.ORDER, orderId,
                orderId.toString().substring(0, 8), storeId, changes, note);
    }

    /** The store an order's items come from: its pickup store, else its first item's. */
    private static UUID activityStoreOf(Order order) {
        try {
            if (order == null) return null;
            if (order.getPickupStoreId() != null) return order.getPickupStoreId();
            if (order.getItems() != null && !order.getItems().isEmpty()) return order.getItems().get(0).getStoreId();
        } catch (Exception ignored) {
            // the store is a nicety; the entry is recorded without it
        }
        return null;
    }

    /**
     * For the trash and restore entries: the order's store, read with the order taken straight back
     * out of the persistence context, so this copy can never be flushed over the trash's own UPDATE.
     */
    private UUID activityStoreDetached(UUID orderId) {
        if (activity == null) return null;
        try {
            Order o = orderRepo.findById(orderId).orElse(null);
            UUID storeId = activityStoreOf(o);
            if (o != null && entityManager != null) entityManager.detach(o);
            return storeId;
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstPresent(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return (b != null && !b.isBlank()) ? b : null;
    }

    public OrderService(OrderRepository orderRepo,
                        OrderTrackingEventRepository trackingRepo,
                        CartRepository cartRepo,
                        CartItemRepository cartItemRepo,
                        CartItemSpecSelectionRepository cartItemSpecSelectionRepo,
                        UserAddressRepository addressRepo,
                        PaymentTransactionRepository paymentTransactionRepo,
                        StoreLocationRepository storeLocationRepo,
                        StoreProductRepository storeProductRepo,
                        StoreProductVariantRepository storeProductVariantRepo,
                        com.buyology.ecommerce.product.repository.ProductRepository productRepository,
                        @org.springframework.beans.factory.annotation.Value(
                                "${app.stock.enforce-product-quantity:false}") boolean enforceProductStock,
                        @org.springframework.beans.factory.annotation.Value(
                                "${delivery.express-enabled:false}") boolean expressEnabled,
                        CashOnDeliveryPolicy cashOnDeliveryPolicy,
                        VatPolicy vatPolicy,
                        ProductTranslationRepository productTranslationRepository,
                        ProductMediaRepository productMediaRepository,
                        UserProfilesRepository userProfileRepo,
                        com.buyology.ecommerce.user.repository.UserRepository userRepo,
                        com.buyology.ecommerce.user.service.AccountStatusValidator accountStatusValidator,
                        CurrencyExchangeService currencyExchangeService,
                        DeliveryFeePolicy deliveryFeePolicy,
                        ObjectMapper objectMapper,
                        CourierServiceClient courierServiceClient,
                        SimpMessagingTemplate messagingTemplate,
                        ContaboObjectService contaboObjectService,
                        OutboxEventRepository outboxEventRepository,
                        PromoCodeService promoCodeService,
                        com.buyology.ecommerce.notification.service.PushNotificationService pushService,
                        com.buyology.ecommerce.supplier.repository.SupplierRepository supplierRepository,
                        com.buyology.ecommerce.role.repository.UserRoleRepository userRoleRepository,
                        com.buyology.ecommerce.courier.profile.repository.CourierProfileRepository courierProfileRepository,
                        com.buyology.ecommerce.common.service.EmailService emailService,
                        com.buyology.ecommerce.auth.repository.AuthCredentialRepository authCredentialRepository,
                        org.springframework.beans.factory.ObjectProvider<com.buyology.ecommerce.payment.service.PaymentService> paymentServiceProvider,
                        com.buyology.ecommerce.membership.service.CreditReturnService creditReturnService,
                        org.springframework.beans.factory.ObjectProvider<OrderService> selfProvider,
                        com.buyology.ecommerce.store.service.StockReservationService stockReservationService,
                        com.buyology.ecommerce.quiqup.service.QuiqupCancelService quiqupCancelService,
                        com.buyology.ecommerce.cart.service.CartCheckoutCleanupService cartCheckoutCleanupService,
                        com.buyology.ecommerce.payment.service.PaymentAnomalyService paymentAnomalyService,
                        com.buyology.ecommerce.payment.service.PaidAmountPolicy paidAmountPolicy,
                        com.buyology.ecommerce.payment.repository.PaymentAnomalyRepository paymentAnomalyRepo,
                        org.springframework.context.ApplicationEventPublisher eventPublisher,
                        com.buyology.ecommerce.warranty.service.OrderWarrantyReader orderWarrantyReader) {
        this.orderRepo = orderRepo;
        this.trackingRepo = trackingRepo;
        this.cartRepo = cartRepo;
        this.cartItemRepo = cartItemRepo;
        this.cartItemSpecSelectionRepo = cartItemSpecSelectionRepo;
        this.addressRepo = addressRepo;
        this.paymentTransactionRepo = paymentTransactionRepo;
        this.storeLocationRepo = storeLocationRepo;
        this.storeProductRepo = storeProductRepo;
        this.productRepository = productRepository;
        this.enforceProductStock = enforceProductStock;
        this.expressEnabled = expressEnabled;
        this.cashOnDeliveryPolicy = cashOnDeliveryPolicy;
        this.vatPolicy = vatPolicy;
        this.storeProductVariantRepo = storeProductVariantRepo;
        this.productTranslationRepository = productTranslationRepository;
        this.productMediaRepository = productMediaRepository;
        this.userProfileRepo = userProfileRepo;
        this.userRepo = userRepo;
        this.accountStatusValidator = accountStatusValidator;
        this.currencyExchangeService = currencyExchangeService;
        this.deliveryFeePolicy = deliveryFeePolicy;
        this.objectMapper = objectMapper;
        this.courierServiceClient = courierServiceClient;
        this.messagingTemplate = messagingTemplate;
        this.contaboObjectService = contaboObjectService;
        this.outboxEventRepository = outboxEventRepository;
        this.promoCodeService = promoCodeService;
        this.pushService = pushService;
        this.supplierRepository = supplierRepository;
        this.userRoleRepository = userRoleRepository;
        this.courierProfileRepository = courierProfileRepository;
        this.emailService = emailService;
        this.authCredentialRepository = authCredentialRepository;
        this.paymentServiceProvider = paymentServiceProvider;
        this.creditReturnService = creditReturnService;
        this.selfProvider = selfProvider;
        this.stockReservationService = stockReservationService;
        this.quiqupCancelService = quiqupCancelService;
        this.cartCheckoutCleanupService = cartCheckoutCleanupService;
        this.paymentAnomalyService = paymentAnomalyService;
        this.paidAmountPolicy = paidAmountPolicy;
        this.paymentAnomalyRepo = paymentAnomalyRepo;
        this.eventPublisher = eventPublisher;
        this.orderWarrantyReader = orderWarrantyReader;
    }

    // =========================================================================
    // Create order
    // =========================================================================

    /**
     * Whether the customer's money has already been taken by the time this checkout runs.
     *
     * <p>It decides ONE thing — what re-pricing is allowed to do when the basket's live prices no
     * longer match the ones the customer was quoted — and it decides it in opposite directions,
     * because the two situations are not the same situation:
     *
     * <ul>
     *   <li>{@link #BEFORE_CAPTURE} — nothing has been charged yet, so a basket that got DEARER is
     *       refused and the customer re-confirms. Refusing costs them a reload; carrying on would
     *       charge them more than the screen said.</li>
     *   <li>{@link #AFTER_CAPTURE} — the money is taken and the decision is made, so the quoted total
     *       is authoritative. Re-pricing may not refuse (the throw would roll back the transaction and
     *       leave a captured payment with no order at all), may not rewrite the total in either
     *       direction, and may not decide anything. A difference is an anomaly for a human, recorded
     *       by the caller that knows about the payment.</li>
     * </ul>
     *
     * <p>Both halves were learnt the hard way: the refusal, written for the order-first flow, escaped
     * into the cart-first payment listener, where it destroyed exactly the orders it was written to
     * protect — customer charged, gateway confirmation shown, no order, nothing shipped, and no record
     * that anything had happened.
     */
    enum CapturePhase {
        /** No money taken yet: a price rise refuses the checkout. */
        BEFORE_CAPTURE,
        /** Money already captured against the quoted total: record a difference, never act on it. */
        AFTER_CAPTURE
    }

    /**
     * Creates an order from a CHECKED_OUT cart.
     * The order starts in PENDING_PAYMENT; it transitions to PAID automatically
     * when the payment webhook fires a PaymentSucceededEvent.
     */
    @Transactional
    public OrderResponse createOrder(UUID userId, UUID authCredentialId, CreateOrderRequest req) {
        return createOrder(userId, authCredentialId, req, CapturePhase.BEFORE_CAPTURE);
    }

    /**
     * The same checkout, told whether the money is already in.
     *
     * <p>Only the cart-first payment listener passes {@link CapturePhase#AFTER_CAPTURE}: there the
     * gateway settles first and the order is built from the cart afterwards. Everything else — the
     * controller, Buy Now — is pre-capture and keeps the refusal.
     *
     * <p>{@code @Transactional} on this overload as well as on the one above, and not only because a
     * guard test insists: the listener reaches it by plain self-invocation, so this annotation is what
     * documents that every write below belongs to one transaction.
     */
    @Transactional
    public OrderResponse createOrder(UUID userId, UUID authCredentialId, CreateOrderRequest req,
                                     CapturePhase phase) {
        // Block ordering for accounts pending deletion — they must recover their account first.
        accountStatusValidator.requireActiveAccount(userId);

        Cart cart = cartRepo.findById(req.getCartId())
                .orElseThrow(() -> new IllegalArgumentException("Cart not found: " + req.getCartId()));

        if (cart.getAuthCredential() == null ||
                !authCredentialId.equals(cart.getAuthCredential().getId())) {
            throw new IllegalArgumentException("Cart does not belong to the authenticated user");
        }

        // After the ownership check, so nobody can hold a stranger's cart, and before anything reads
        // the cart's state. A double-click on Place Order waits here, then finds the order the first
        // click made and reuses it, instead of racing it to a second one. See CartRowLock.
        cartRepo.lockForEdit(cart);

        if (cart.getStatus() != Cart.CartStatus.CHECKED_OUT) {
            throw new IllegalStateException(
                    "Cart must be in CHECKED_OUT status to create an order. Current status: " + cart.getStatus());
        }

        // Idempotency, in two halves.
        //
        // The PAID half is unconditional and runs before anything else is loaded: a PAID order
        // means this cart's money is already taken, and nothing about coupons, addresses or
        // delivery methods may ever cause a second order — or a second charge — for it. Running it
        // first also keeps it reachable when the profile or promo checks below would throw.
        //
        // The PENDING_PAYMENT half is decided LATER, once the current checkout has been fully
        // resolved — because deciding it on the cart subtotal alone was the bug: a promo, an
        // address change or a switch to pickup leaves the subtotal untouched, and the customer got
        // the old order verbatim. See CheckoutIdentity.
        List<Order> priorOrders = orderRepo.findAllByCartIdAndStatusInOrderByCreatedAtDesc(
                cart.getId(), List.of(OrderStatus.PENDING_PAYMENT, OrderStatus.PAID));
        for (Order prior : priorOrders) {
            if (prior.getStatus() == OrderStatus.PAID) {
                log.info("[ORDER] createOrder: cart {} is already PAID by order {} — returning it "
                        + "(idempotent)", cart.getId(), prior.getId());
                return toOrderResponse(prior);
            }
        }

        // Only the lines the shopper has ticked become the order. Unticked lines stay in the cart
        // untouched: not priced, not stock-decremented, not shipped, not charged.
        List<CartItem> cartItems = cartItemRepo.findByCartIdAndSelectedTrue(cart.getId());
        if (cartItems.isEmpty()) {
            throw new IllegalStateException("Cannot create an order: no items are selected for checkout");
        }

        // Before re-pricing, because re-pricing rewrites cart.totalPrice from the lines and would hide
        // the disagreement this has to see. See reconcileStoredTotal.
        if (phase == CapturePhase.BEFORE_CAPTURE) {
            reconcileStoredTotal(cart, cartItems);
        }

        // The price the basket is SHOWING has to be the price we charge — and this has to happen HERE,
        // before anything else in this method looks at a price.
        //
        // Every line's unit price was frozen when it was added to the cart and, until V60, nothing
        // ever re-read it: the order loop copies cartItem.getUnitPrice() verbatim and the subtotal is
        // cart.getTotalPrice(), the sum of those same frozen figures. Safe only while a discount could
        // not change on its own. Now one can expire, so the basket is re-priced against the live
        // windows and a checkout that got DEARER is refused instead of silently billed.
        //
        // Above the reuse decision, not below it, and that placement IS the fix. Everything after this
        // point reads the basket's prices: resolveFulfilment puts the subtotal through the
        // free-delivery threshold, and CheckoutIdentity compares prior.getSubtotal() and each line's
        // unitPrice against the cart's. Run afterwards, the guard was unreachable on the one path that
        // needed it most — a second createOrder for a cart whose sale has since ended matched a prior
        // PENDING_PAYMENT order on the STAMPED figures, was handed back at the old sale price, and
        // returned before any re-pricing happened. The correctness of the price then depended on the
        // client having reloaded the basket first, which is exactly the assumption CartLinePricing
        // exists to remove. It cuts the mirror case too: a sale that starts after the order was cut no
        // longer leaves the customer reusable at the old, higher price while every card shows the new
        // one — the cart re-prices down, the identity check no longer matches, and the stale order is
        // superseded.
        //
        // AFTER_CAPTURE it does none of that and returns, because all three of those actions are
        // wrong once the money is taken — see CapturePhase.
        repriceForCheckout(cart, cartItems, phase);

        // The order is priced from the same lines it copies, never from the stored total. That total
        // is a cached sum, and it used to be taken as the subtotal here while the real lines were
        // copied beside it with no comparison: two racing edits left it at 10 over a 20,000 laptop,
        // the customer paid 35 and the laptop shipped. Everything below reads this one figure.
        BigDecimal subtotal = CartLinePricing.subtotalOf(cartItems);

        // Fulfilment follows the server-priced cart's market. A browsing preference can be
        // stale (or changed on another device after capture); it must not relocate the goods.
        UserProfiles profile = userProfileRepo.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("User profile not found"));

        if (phase == CapturePhase.BEFORE_CAPTURE) requireCustomerPhone(profile);

        String marketCountry = cart.getCountryCode();
        if (marketCountry == null || marketCountry.isBlank()) {
            marketCountry = profile.getSelectedCountryCode();
        }

        // Resolve the CURRENT checkout completely — method after the EXPRESS downgrade, the fee
        // that method actually costs, and where the goods go — before deciding anything about
        // prior orders. The reuse decision needs the resolved values, not the request's.
        FulfilmentPlan plan = resolveFulfilment(userId, req, cart, cartItems, profile, marketCountry, subtotal);

        // What the order will be stamped with; also inputs to the reuse decision.
        String currency = cart.getCurrency();
        if (currency == null || currency.isBlank()) {
            currency = profile.getPreferredCurrency();
        }
        String orderCountryCode = (marketCountry != null && !marketCountry.isBlank())
                ? marketCountry : plan.country();

        // How the customer intends to pay. Absent means ONLINE, which is what every order was
        // before cash on delivery existed — so an unchanged storefront keeps behaving identically.
        OrderPaymentMethod paymentMethod = req.getPaymentMethod() == null
                ? OrderPaymentMethod.ONLINE
                : req.getPaymentMethod();

        // The PENDING_PAYMENT half of the idempotency: reuse a prior order only when EVERY price-
        // and fulfilment-deciding input still matches; supersede the rest. A double-tap matches
        // trivially. A changed checkout supersedes — which returns the stale order's stock (via
        // transitionTo) and its promo reservation before the fresh order asks for both.
        Order reusable = null;
        for (Order prior : priorOrders) {
            if (reusable == null && CheckoutIdentity.isSameCheckout(
                    prior, subtotal, cartItems, req, plan, currency, orderCountryCode, paymentMethod)) {
                reusable = prior;
            } else {
                supersedeStaleOrder(prior, cart.getId());
            }
        }
        if (reusable != null) {
            log.info("[ORDER] createOrder: reusing PENDING_PAYMENT order {} for cart {} — the "
                    + "checkout is identical (idempotent)", reusable.getId(), cart.getId());
            return toOrderResponse(reusable);
        }

        // Build order
        Order order = new Order();
        order.setUserId(userId);
        order.setAuthCredentialId(authCredentialId);
        order.setCartId(cart.getId());
        order.setDeliveryMethod(plan.method());
        order.setShippingFee(plan.shippingFee());
        order.setEstimatedDeliveryTime(plan.estimatedDeliveryTime());
        order.setCountry(plan.country());
        if (plan.method() == DeliveryMethod.PICKUP) {
            order.setPickupStoreId(plan.pickupStoreId());
            order.setPickupStoreName(plan.pickupStoreName());
            order.setPickupStoreAddress(plan.pickupStoreAddress());
            // Pickup contact + market snapshot (no delivery address).
            order.setRecipientFirstName(profile.getUser() != null ? profile.getUser().getFirstName() : null);
            order.setRecipientLastName(profile.getUser() != null ? profile.getUser().getLastName() : null);
            order.setRecipientPhone(profile.getPhoneNumber());
        } else {
            UserAddress address = plan.address();
            // Address snapshot
            order.setDeliveryAddressId(address.getId());
            // Old addresses may predate the contact completed inline at checkout. Preserve
            // an explicitly saved recipient, otherwise use the now-complete account contact.
            order.setRecipientFirstName(firstNonBlank(address.getFirstName(),
                    profile.getUser() == null ? null : profile.getUser().getFirstName()));
            order.setRecipientLastName(firstNonBlank(address.getLastName(),
                    profile.getUser() == null ? null : profile.getUser().getLastName()));
            order.setRecipientPhone(firstNonBlank(address.getPhoneNumber(), profile.getPhoneNumber()));
            order.setAddressLine1(address.getAddressLine1());
            order.setAddressLine2(address.getAddressLine2());
            order.setCity(address.getCity());
            order.setState(address.getState());
            order.setPostalCode(address.getPostalCode());
            order.setDeliveryLatitude(address.getLatitude());
            order.setDeliveryLongitude(address.getLongitude());
        }

        transitionTo(order, OrderStatus.PENDING_PAYMENT);

        // Pricing, from the subtotal of the lines — see where it is computed, above resolveFulfilment.
        BigDecimal discount = BigDecimal.ZERO;
        UUID appliedPromoId = null;

        if (req.getCouponCode() != null && !req.getCouponCode().isBlank()) {
            List<PromoCodeService.PromoLine> promoLines = cartItems.stream()
                    .map(ci -> new PromoCodeService.PromoLine(ci.getProduct().getId(), ci.getTotalPrice()))
                    .toList();
            ValidatePromoCodeResponse promoResult = promoCodeService.validateForOrder(
                    req.getCouponCode(), userId, subtotal, currency, promoLines);
            if (promoResult.isValid()) {
                discount = promoResult.getDiscountAmount();
                appliedPromoId = promoResult.getPromoCodeId();
            }
        }

        // Clamp discount so it can never exceed subtotal + shipping (otherwise the total
        // would go negative). Then clamp the total at zero as a final safety floor.
        BigDecimal grossTotal = subtotal.add(order.getShippingFee());
        if (discount.compareTo(grossTotal) > 0) {
            discount = grossTotal;
        }
        if (discount.compareTo(BigDecimal.ZERO) < 0) {
            discount = BigDecimal.ZERO;
        }
        BigDecimal netTotal = grossTotal.subtract(discount);
        if (netTotal.compareTo(BigDecimal.ZERO) < 0) {
            netTotal = BigDecimal.ZERO;
        }

        // The total is the discounted total, full stop. Catalogue prices already include VAT, so
        // there is nothing to add — adding it charged the tax a second time and every customer paid
        // 5% over the price they were shown.
        //
        // VAT is still recorded, because an invoice has to name it: it is the portion of what the
        // customer pays that IS tax, extracted from the amount rather than added to it. Snapshotted
        // with its rate, because rates change and an old order must still say what it was taxed at.
        //
        // Same VatPolicy the cart preview reads, so the number on the basket page and the number the
        // gateway charges cannot drift apart.
        BigDecimal totalAmount = netTotal;
        BigDecimal vat = vatPolicy.vatIncludedIn(totalAmount, orderCountryCode);

        order.setSubtotal(subtotal);
        order.setDiscount(discount);
        order.setVatAmount(vat);
        // Gated on the market being taxed, not on the amount landing above zero. A zero-value order
        // in a taxed market should still report the rate it was taxed at, and "rate is null" should
        // mean "this market has no VAT" rather than "this order happened to round to nothing".
        order.setVatRatePercent(vatPolicy.appliesTo(orderCountryCode) ? vatPolicy.ratePercent() : null);
        order.setTotalAmount(totalAmount);

        // Cash on delivery is checked HERE and not at the storefront's discretion, and it is
        // checked against the final total rather than the subtotal — shipping and the discount both
        // move the number the courier would actually be asked to collect, so a cap applied to the
        // subtotal is a cap on the wrong figure.
        //
        // Placed after pricing and before anything is persisted: this order has not reserved the
        // promo code or taken stock yet, so a refusal costs the customer nothing but a message.
        order.setPaymentMethod(paymentMethod);
        if (paymentMethod == OrderPaymentMethod.CASH_ON_DELIVERY) {
            String refusal = cashOnDeliveryPolicy.rejectionReason(orderCountryCode, totalAmount, currency);
            if (refusal != null) {
                log.warn("[ORDER] Cash on delivery refused for user {} (country={} total={} {}): {}",
                        userId, orderCountryCode, totalAmount, currency, refusal);
                throw new IllegalArgumentException(refusal);
            }
        }

        order.setCurrency(currency);
        order.setCountryCode(orderCountryCode);
        order.setCouponCode(req.getCouponCode());
        order.setPromoCodeId(appliedPromoId);

        order = orderRepo.save(order);

        // Take the code out of circulation now, not when the order is paid.
        //
        // Redemptions used to be recorded only at PAID, and every limit check counted redemptions,
        // so a code sat there looking unused for as long as an order went unpaid. Ten orders could
        // each be created carrying the same single-use code, each pass validation, and each keep
        // its discount once paid. Reserving at checkout closes that: the second order sees the
        // first order's claim. The reservation is released if this order is cancelled or its
        // payment fails, so an unpaid order does not hold a code forever.
        //
        // A refusal here means the code ran out between validating it and claiming it — a genuine
        // race for its last use. The order is still PENDING_PAYMENT and nobody has been charged, so
        // the discount comes back off and the customer sees the real total before paying.
        if (appliedPromoId != null
                && !promoCodeService.reserveUsage(appliedPromoId, order.getId(), userId, discount)) {
            log.warn("[ORDER] Promo {} was exhausted before order {} could claim it — "
                    + "removing the {} discount", appliedPromoId, order.getId(), discount);
            order.setPromoCodeId(null);
            order.setDiscount(BigDecimal.ZERO);
            order.setTotalAmount(grossTotal);
            // Re-extract: the total just changed, and the VAT stored against it was computed from the
            // discounted figure. Leaving it would record a tax amount that does not correspond to the
            // total on the same row — wrong on the invoice, and wrong in any report that trusts the
            // pair. This was already inconsistent before VAT became inclusive; it is fixed here
            // because this is the line that moves the total.
            order.setVatAmount(vatPolicy.vatIncludedIn(grossTotal, orderCountryCode));
            order = orderRepo.save(order);
        }

        // Convert cart items to order items, decrementing store inventory atomically.
        for (CartItem cartItem : cartItems) {
            // A distributor's region-store listing keeps its OWN count (V84) and sells only the units in that
            // store: the line takes them there (a variant line from its per-store variant row) and never
            // touches the product-wide counts below, which are Dithari's and are refreshed from ERPNext.
            // Every Dithari listing has no own count, so storeStock is false and nothing below changes for it.
            boolean storeStock = takeStoreStock(cartItem);

            // Decrement stock atomically and guard against overselling. Stock lives on
            // StoreProductVariant only — items without a variant have no stock to track,
            // so they are skipped (StoreProduct has no stock column). This runs inside the
            // surrounding @Transactional boundary so a failed guard rolls back the order.
            if (!storeStock && cartItem.getVariant() != null && cartItem.getStoreId() != null) {
                int updated = storeProductVariantRepo.decrementStock(
                        cartItem.getStoreId(),
                        cartItem.getProduct().getId(),
                        cartItem.getVariant().getId(),
                        cartItem.getQuantity());
                if (updated != 1) {
                    // The same exception type as the product-level refusal, deliberately. These are the
                    // same event to a customer, and while this one was an IllegalStateException it (a)
                    // answered them with raw UUIDs and (b) slipped past the catch in the cart-first
                    // webhook path that exists to stop a stock refusal losing a captured payment — and
                    // for a product WITH variants this is the refusal that actually fires.
                    throw new InsufficientStockException(
                            cartItem.getProduct().getId(),
                            cartItem.getProduct().getSku(),
                            cartItem.getQuantity(),
                            null);
                }
            }

            // Take the units off the product's own stock, and refuse the order if they are not
            // there. This is the guard for every variant-less line — which is not an edge case:
            // it is every ERP- and spreadsheet-imported refurbished machine, and it is every
            // Buy Now order, since buyNow always builds its cart item with a null variant.
            //
            // This used to be a soft decrement floored at 0 that, by its own comment, "never
            // blocks the order", so a single physical laptop could be sold any number of times.
            // A statement rather than a read-modify-write on the entity: the >= predicate is
            // evaluated by Postgres under the row lock, so two orders racing for the last unit
            // cannot both pass, and it composes with the restore in StockReservationService when
            // a stale order is superseded inside this same transaction.
            //
            // Product-level stock. Whether this REFUSES an order is deliberately a configuration
            // decision, and it defaults to off.
            //
            // products.stock_quantity is not an inventory count and never has been. V12 introduced
            // it as an "admin-managed stock quantity ... when set and low (< 5) the storefront shows
            // an 'almost sold out' urgency message", and the decrement here was floored at zero and
            // by its own comment "never blocks the order". So the column has been counting DOWN past
            // whatever an admin once typed, for every order, for as long as it has existed — which
            // means a product that has simply sold well sits at 0 today while still being on sale.
            //
            // Enforcing it turned every one of those into a refused checkout. That is why this is a
            // switch rather than a behaviour: the guard is correct, the data underneath it is not
            // trustworthy yet. Audit and backfill stock_quantity, then set
            // app.stock.enforce-product-quantity=true.
            //
            // Real inventory is StoreProductVariant.stock, guarded unconditionally above. Nothing
            // here weakens that.
            Product orderedProduct = cartItem.getProduct();

            // ── The count that is allowed to refuse this order ───────────────────────────────────
            //
            // available_quantity: null means nobody has stated a figure for this product, so it
            // sells without a ceiling exactly as the whole catalogue did before V55. A number means
            // somebody vouched for it, and we do not sell past it.
            //
            // A conditional UPDATE decides, not a comparison here, because two customers can be in
            // this method at the same time for the same last unit. Postgres evaluates `>= :qty`
            // while holding the row lock, so exactly one of them gets a row back.
            //
            // Enforced for PRE_ORDER products too, unlike the legacy guard below — see
            // ProductRepository.takeAvailableQuantity for why.
            if (!storeStock && orderedProduct.tracksAvailableQuantity()) {
                int taken = productRepository.takeAvailableQuantity(
                        orderedProduct.getId(), cartItem.getQuantity());
                if (taken != 1) {
                    throw new InsufficientStockException(
                            orderedProduct.getId(),
                            orderedProduct.getSku(),
                            cartItem.getQuantity(),
                            orderedProduct.getAvailableQuantity());
                }
                // Selling the last unit is what makes a product sold out, and the storefront derives
                // its in-stock badge and its Add to Cart gate from availabilityStatus alone — so
                // without this a depleted product went on advertising itself as available and refused
                // the add instead.
                productRepository.markOutOfStockIfAvailableDepleted(orderedProduct.getId());
            }

            boolean tracksStock = !storeStock && orderedProduct.getStockQuantity() != null
                    && orderedProduct.getAvailabilityStatus() != Product.AvailabilityStatus.PRE_ORDER;

            if (tracksStock && enforceProductStock) {
                int taken = productRepository.decrementStockIfAvailable(
                        orderedProduct.getId(), cartItem.getQuantity());
                if (taken != 1) {
                    throw new InsufficientStockException(
                            orderedProduct.getId(),
                            orderedProduct.getSku(),
                            cartItem.getQuantity(),
                            orderedProduct.getStockQuantity());
                }
            } else if (!storeStock && orderedProduct.getStockQuantity() != null) {
                // The historical behaviour: count down, floor at zero, never refuse. Kept so the
                // urgency message keeps working while the guard is off.
                //
                // A statement, not a write to the loaded entity. Mutating it here was overwriting the
                // bulk restore that supersedeStaleOrder had just performed in this same transaction,
                // because the entity still held its pre-restore value and won at flush — so every Buy
                // Now retry sank this counter by an extra unit. See
                // ProductRepository.decrementStockFlooredAtZero.
                productRepository.decrementStockFlooredAtZero(
                        orderedProduct.getId(), cartItem.getQuantity());
            }

            // Safe either way: selling the last unit is what makes a product out of stock, and
            // nothing recomputed this before. The storefront's in-stock badge and Add to Cart gate
            // are both derived from availabilityStatus alone, so a sold-out product went on
            // advertising itself as available. This only ever moves IN_STOCK -> OUT_OF_STOCK for a
            // product whose count has actually reached zero.
            if (tracksStock) {
                productRepository.markOutOfStockIfDepleted(orderedProduct.getId());
            }

            OrderItem item = new OrderItem();
            item.setOrder(order);
            item.setProductId(cartItem.getProduct().getId());
            item.setVariantId(cartItem.getVariant() != null ? cartItem.getVariant().getId() : null);
            item.setStoreId(cartItem.getStoreId());
            item.setProductSku(cartItem.getProduct().getSku());
            item.setVariantSku(cartItem.getVariant() != null ? cartItem.getVariant().getSku() : null);
            item.setQuantity(cartItem.getQuantity());
            item.setUnitPrice(cartItem.getUnitPrice());
            // The pre-discount figure the basket struck through, copied onto the order for the same
            // reason every other number here is: it is the evidence of WHICH advertised price was
            // honoured. Without it the order, the receipt and the order response can show what was
            // charged but not what the customer was told they were saving, and a consumer-protection
            // question about a sale price has no answer in the record.
            item.setOriginalUnitPrice(cartItem.getOriginalUnitPrice());
            item.setTotalPrice(cartItem.getTotalPrice());
            item.setSupplierId(cartItem.getProduct().getSupplierId());
            item.setStoreStockTaken(storeStock);
            order.getItems().add(item);
        }

        // Record that this order is now holding stock. Every line above either decremented the
        // store listing, or soft-decremented the product's display stock, or both — and the loop
        // throws on a failed decrement, so reaching here means they all succeeded. This stamp is
        // what tells StockReservationService there is something to give back, and its absence is
        // what stops B2B quote orders (which never come through here and never decrement) from
        // being credited units they never took.
        order.setStockReservedAt(Instant.now());

        // Initial tracking event
        appendTrackingEvent(order, OrderStatus.PENDING_PAYMENT, "Order created, awaiting payment",
                null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");

        order = orderRepo.save(order);

        // NOTE: promo usage is now recorded on payment success (recordPromoUsageOnPaid),
        // not here — so a code only counts as redeemed once the order is actually paid.

        // A cash order is FINISHED being placed here. Everything that happens when an order is
        // confirmed hung off the payment-success path only, and a cash order never reaches PAID by
        // design — so without this a customer placed a cash order and nobody was told: no
        // confirmation email, no supplier or superadmin notification, nothing handed to ERP, and the
        // basket still full of the items they had just bought.
        if (paymentMethod == OrderPaymentMethod.CASH_ON_DELIVERY) {
            applyCashOrderPlaced(order, cart.getId());
        }

        return toOrderResponse(order);
    }

    /**
     * Takes a line's units from the store's OWN count when its listing keeps one (a distributor's region
     * store, V84), and refuses the order when they are not there.
     *
     * <p>The listing's mode is read from the row, not from a loaded entity, and the take is a conditional
     * statement like every other stock take here, so two orders racing for the last unit cannot both pass. A
     * variant line takes from its per-store variant row (already the store's own) and a variant-less line
     * from {@code store_products.stock_on_hand}; neither touches the product-wide counts, which belong to
     * Dithari's own stores.
     *
     * @return true when the units were taken from the store's own count; false when the listing keeps none
     *         (every Dithari listing), which leaves the line to the product-wide path exactly as before
     */
    private boolean takeStoreStock(CartItem cartItem) {
        if (cartItem.getStoreId() == null || cartItem.getProduct() == null) {
            return false;
        }
        UUID storeId = cartItem.getStoreId();
        UUID productId = cartItem.getProduct().getId();
        java.util.Optional<Integer> own = storeProductRepo.findStockOnHand(storeId, productId);
        if (own.isEmpty()) {
            return false;
        }
        int qty = cartItem.getQuantity();
        int taken = cartItem.getVariant() != null
                ? storeProductVariantRepo.decrementStock(storeId, productId, cartItem.getVariant().getId(), qty)
                : storeProductRepo.takeStoreStock(storeId, productId, qty);
        if (taken != 1) {
            // Same exception as every other stock refusal: the customer message names the number, and the
            // cart-first webhook path catches it so a captured payment is not lost.
            throw new InsufficientStockException(productId, cartItem.getProduct().getSku(), qty,
                    cartItem.getVariant() != null ? null : own.get());
        }
        return true;
    }

    /**
     * The side effects a cash order has to run at CREATION, because it has no payment to wait for.
     *
     * <p>Its counterparts fire on payment success for a card order. A cash order never passes through
     * PAID — its money arrives at the end of a journey the parcel has already made — so "when the money
     * lands" is the wrong trigger for all of it and "when the order is placed" is the right one.
     *
     * <p>The promo redemption is the one thing deliberately NOT moved here. Redemption is recorded when
     * an order is actually paid, and for a cash order that is when the cash is booked — see
     * {@link #recordCashOnDeliveryCollected}. Recording it now would let an abandoned cash order burn a
     * single-use code nobody ever paid with.
     *
     * <p>Each step is isolated: a failure in any one of them must not roll back an order that has
     * already taken stock and been promised to the customer.
     */
    private void applyCashOrderPlaced(Order order, UUID cartId) {
        try {
            notifyNewOrder(order);
        } catch (Exception e) {
            log.error("[ORDER] Cash order {} placed but suppliers/admins were not notified: {}",
                    order.getId(), e.getMessage(), e);
        }
        try {
            sendOrderConfirmationEmailFor(order);
        } catch (Exception e) {
            log.error("[ORDER] Cash order {} placed but the confirmation email failed: {}",
                    order.getId(), e.getMessage(), e);
        }
        try {
            // Same handoff a paid order makes. ERPNext needs the sales order whether the money has
            // arrived yet or not — the goods are about to leave either way.
            eventPublisher.publishEvent(new OrderPaidEvent(order.getId()));
        } catch (Exception e) {
            log.error("[ORDER] Cash order {} placed but the downstream handoff failed: {}",
                    order.getId(), e.getMessage(), e);
        }
        try {
            // Without this the basket keeps the items that were just ordered, and findEditableCart
            // resumes a CHECKED_OUT cart as ACTIVE — so the customer sees them again and can order
            // the same goods a second time, taking stock twice.
            cartCheckoutCleanupService.clearOrderedItems(cartId);
        } catch (Exception e) {
            log.error("[ORDER] Cash order {} placed but its cart was not cleared: {}",
                    order.getId(), e.getMessage(), e);
        }
    }

    /**
     * Everything about a checkout that decides the delivery fee and where the goods go.
     *
     * <p>Package-private so {@link CheckoutIdentity} can compare a prior order against it without
     * reaching into OrderService.
     */
    record FulfilmentPlan(DeliveryMethod method,
                          BigDecimal shippingFee,
                          String estimatedDeliveryTime,
                          UUID pickupStoreId, String pickupStoreName, String pickupStoreAddress,
                          UUID addressId, UserAddress address,
                          String country) {
    }

    /**
     * Resolves the current checkout — validation, the EXPRESS downgrade, the fee — WITHOUT touching
     * an order. Extracted from createOrder so the result exists before the reuse decision: whether
     * a prior order is still this checkout can only be judged against the RESOLVED method and fee,
     * not the raw request.
     */
    private FulfilmentPlan resolveFulfilment(UUID userId, CreateOrderRequest req, Cart cart,
                                             List<CartItem> cartItems, UserProfiles profile,
                                             String marketCountry, BigDecimal subtotal) {
        if (req.getDeliveryMethod() == DeliveryMethod.PICKUP) {
            // ── Store pickup: customer collects from a chosen branch; no address, no shipping ──
            if (req.getPickupStoreId() == null) {
                throw new IllegalArgumentException("Please choose a store to pick up from.");
            }
            StoreLocation branch = storeLocationRepo
                    .findByStoreIdAndIsPrimary(req.getPickupStoreId(), true)
                    .orElseGet(() -> storeLocationRepo
                            .findAllByStoreIdAndIsActive(req.getPickupStoreId(), true)
                            .stream().findFirst().orElse(null));
            if (branch == null) {
                throw new IllegalArgumentException("The selected store is not available for pickup.");
            }
            Store pickupStore = branch.getStore();
            if (pickupStore == null) {
                throw new IllegalArgumentException("The selected store is not available for pickup.");
            }

            // The customer may only collect from a store in their own market/country.
            String storeCountry = (branch.getCountry() != null && !branch.getCountry().isBlank())
                    ? branch.getCountry()
                    : (pickupStore.getCountry() != null ? pickupStore.getCountry().getCode() : null);
            if (marketCountry != null && !marketCountry.isBlank()
                    && storeCountry != null && !isSameCountry(storeCountry, marketCountry)) {
                throw new IllegalArgumentException(
                        "You can only pick up from a store in your selected country (" + marketCountry + ").");
            }

            return new FulfilmentPlan(DeliveryMethod.PICKUP, BigDecimal.ZERO,
                    estimateDeliveryTime(DeliveryMethod.PICKUP),
                    pickupStore.getId(), pickupStore.getName(), buildPickupAddress(branch),
                    null, null, storeCountry);
        }

        UserAddress address = addressRepo.findById(req.getAddressId())
                .orElseThrow(() -> new IllegalArgumentException(
                        req.getAddressId() == null
                                ? "addressId is required for delivery"
                                : "Address not found: " + req.getAddressId()));

        if (address.getUser() == null || !userId.equals(address.getUser().getId())) {
            throw new IllegalArgumentException("Address does not belong to the authenticated user");
        }

        // The delivery address must be in the goods' market (when one is set).
        if (marketCountry != null && !marketCountry.isBlank()
                && !isSameCountry(address.getCountry(), marketCountry)) {
            throw new IllegalArgumentException("This cart is for delivery in " + marketCountry
                    + ", but your selected address is in " + address.getCountry()
                    + ". Please choose a delivery address in " + marketCountry + ".");
        }

        // Honor the customer's choice. EXPRESS is re-validated against the address (store within
        // the 30-min radius); if it can't be fulfilled we quietly downgrade to REGULAR rather than
        // failing the order — this must never throw, so it can't regress an order that previously
        // succeeded.
        DeliveryMethod requested = req.getDeliveryMethod();
        DeliveryMethod method;
        if (requested == DeliveryMethod.EXPRESS) {
            DeliveryMethod resolved;
            try {
                resolved = resolveDeliveryMethod(cartItems, address);
            } catch (RuntimeException ex) {
                resolved = DeliveryMethod.REGULAR;
            }
            method = resolved;
        } else if (requested != null) {
            method = requested;
        } else {
            method = resolveDeliveryMethod(cartItems, address);
        }
        BigDecimal shippingFee = calculateShippingFee(
                subtotal, cart.getCurrency(), method, address.getCountry());

        return new FulfilmentPlan(method, shippingFee, estimateDeliveryTime(method),
                null, null, null, address.getId(), address, address.getCountry());
    }

    /**
     * Cancels a prior PENDING_PAYMENT order that no longer matches the checkout being submitted.
     *
     * <p>Plain private and REQUIRED — deliberately neither REQUIRES_NEW nor proxied. This is not an
     * after-commit callback; it runs inside createOrder's own transaction, and that is the point:
     * if createOrder rolls back, the stale order must be payable again with its stock and its promo
     * claim intact, not half-cancelled with no replacement.
     *
     * <p>Deliberately does NOT call applyCancellationSideEffects: that path refunds money and
     * emails cancellation notices, and a PENDING_PAYMENT order has taken no money — firing it here
     * would email the customer a cancellation in the middle of their own checkout.
     *
     * <p>Must run BEFORE the promo validation and the stock decrement below it: the stale order is
     * holding the very code and the very units the fresh order is about to ask for.
     */
    private void supersedeStaleOrder(Order stale, UUID cartId) {
        String reason = "Superseded by a re-entered checkout for cart " + cartId;
        log.warn("[ORDER] createOrder: checkout for cart {} no longer matches PENDING_PAYMENT order {} "
                + "(fee/coupon/address/method/basket changed); cancelling it", cartId, stale.getId());
        stale.setCancellationReason(reason);
        // transitionTo stamps cancelledAt and returns the stock, in this transaction.
        transitionTo(stale, OrderStatus.CANCELLED);
        appendTrackingEvent(stale, OrderStatus.CANCELLED, reason,
                null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
        orderRepo.save(stale);
        // Joins this transaction on purpose — see the class comment above.
        promoCodeService.releaseReservation(stale.getId());
    }

    /**
     * Compares the stored total with the lines it is meant to be the sum of, BEFORE the money is
     * captured.
     *
     * <p>They should never differ, and since every cart write takes the cart's row lock they no longer
     * can from here on. This is for what was already stored, and for a replica still on the previous
     * image during a deploy.
     *
     * <p>The two directions are handled the way {@link CheckoutRepricing} handles a price move, and for
     * the same reasons. A total BELOW the lines is a figure the customer may have been shown, so
     * carrying on means charging more than the screen said: it is refused with the same 409 as a price
     * rise, and the basket corrects its own total on the next read, so the customer reloads and places
     * the order once. A total ABOVE the lines is corrected and charged at the lines, because nobody
     * should be stopped to be told they are paying less.
     *
     * <p>After capture it does not run at all. {@code createOrder} still prices from the lines, so a
     * payment that does not cover them is flagged as an underpayment for a human, and nothing here may
     * refuse: see {@link CapturePhase}.
     */
    private void reconcileStoredTotal(Cart cart, List<CartItem> cartItems) {
        BigDecimal stored = cart.getTotalPrice() == null ? BigDecimal.ZERO : cart.getTotalPrice();
        BigDecimal lines = CartLinePricing.subtotalOf(cartItems);
        int comparison = stored.compareTo(lines);
        if (comparison == 0) {
            return;
        }
        log.warn("[ORDER] createOrder: cart {} stores a total of {} but its selected lines add up to {}",
                cart.getId(), stored, lines);
        if (comparison < 0) {
            throw new CartPriceChangedException(null, null, stored, lines);
        }
        cart.setTotalPrice(lines);
        cartRepo.save(cart);
    }

    /**
     * Brings the selected lines up to their live prices and, BEFORE the money is captured, refuses a
     * basket that got DEARER.
     *
     * <p>The direction matters more than the movement. A customer who is now paying LESS must not be
     * stopped to be told so: the 409 is a status no released storefront or app handles, so refusing a
     * price drop turns good news into a customer who cannot check out — strictly worse than the
     * overcharge the refusal exists to prevent. So a drop (or a level total) is applied and charged,
     * and only a rise is handed back. {@link CheckoutRepricing} holds that decision.
     *
     * <p>Variant lines are re-priced here too, and were the one kind that could never move — they used
     * to be skipped because they were priced from the variant row instead of the listing. Every line
     * is now priced from its parent listing (see {@link com.buyology.ecommerce.cart.service.CartLinePricing}
     * for why a variantId must not decide a price), so there is nothing left to exempt. A line that
     * has stopped being on sale is refused first, by {@link #refuseLinesOffSale}, with a message about
     * availability: that is not a change of price and must not be answered as one.
     *
     * <p>Writing the corrected prices back to the CART, not just to the order, is deliberate: the
     * lines are what the subtotal, the free-delivery threshold and the reuse check all read a few
     * lines later, and the basket must show the customer the same figures on their next read.
     *
     * <p><b>{@link CapturePhase#AFTER_CAPTURE} it does nothing at all, and returns.</b> Not a
     * shortcut — every one of the three things it does above is wrong once the money is taken:
     *
     * <ul>
     *   <li>The <b>refusal</b> is a RuntimeException thrown inside the payment listener's own
     *       transaction. It rolled that transaction back and left a captured payment with no order and
     *       no anomaly: the customer charged, holding a gateway confirmation, with nothing on its way
     *       and nobody alerted. A guard written to stop a customer being overcharged became, here, the
     *       thing that took their money and gave them nothing.</li>
     *   <li>Rewriting the lines and the cart total <b>DOWN</b> made the order record less than was
     *       captured, and {@code isPaidAmountSufficient} only asks whether the payment COVERS the
     *       total — so the overpayment passed, the order went PAID, and the difference was kept with
     *       no record of it anywhere.</li>
     *   <li>Rewriting the total at all also moves {@code cart.totalPrice}, which
     *       {@link CheckoutIdentity} compares against a prior PENDING_PAYMENT order's subtotal: the
     *       order-first order standing on this cart stops matching, is superseded, and is rebuilt at
     *       the new price.</li>
     * </ul>
     *
     * <p>So after capture the quoted total stands, and the difference is recorded instead — by
     * {@code onPaymentSucceeded}, which is the only caller that knows there is a payment to attach it
     * to. See {@link com.buyology.ecommerce.payment.enums.PaymentAnomalyKind#PRICE_CHANGED_AFTER_CAPTURE}.
     *
     * @see com.buyology.ecommerce.cart.service.CartLinePricing
     */
    private void repriceForCheckout(Cart cart, List<CartItem> cartItems, CapturePhase phase) {
        if (phase == CapturePhase.AFTER_CAPTURE) {
            // Nothing to do, and nothing that MAY be done: the quoted total is authoritative once the
            // money is in. onPaymentSucceeded measures the same difference and records it as an
            // anomaly — the javadoc above says what each write below would break if it ran here.
            return;
        }

        CartLinePricing.Basket basket = CartLinePricing.liveListings(storeProductRepo, cartItems);
        refuseLinesOffSale(cartItems, basket);

        // One instant for the whole order, so two lines cannot be judged against different clocks.
        Instant now = Instant.now();
        CheckoutRepricing.Outcome outcome = quotedVersusLive(cartItems, basket, now);
        if (!outcome.anythingMoved()) {
            return;
        }

        if (outcome.dearer()) {
            CheckoutRepricing.Line worst = outcome.largestRise();
            throw new CartPriceChangedException(
                    worst != null ? worst.cartItemId() : null,
                    worst != null ? worst.productSku() : null,
                    outcome.stampedTotal(), outcome.liveTotal());
        }

        Map<UUID, CartItem> byId = new java.util.HashMap<>();
        for (CartItem item : cartItems) {
            byId.put(item.getId(), item);
        }
        for (CheckoutRepricing.Line moved : outcome.moved()) {
            CartItem item = byId.get(moved.cartItemId());
            item.setUnitPrice(moved.live());
            item.setOriginalUnitPrice(moved.liveOriginal());
            item.setTotalPrice(moved.live().multiply(BigDecimal.valueOf(item.getQuantity())));
            cartItemRepo.save(item);
        }
        // cart.totalPrice is BY DEFINITION the selected subtotal (CartService.recalculateCartTotal),
        // and cartItems IS the selected set — so this is that same sum, recomputed from the lines
        // this method just corrected.
        BigDecimal selectedSubtotal = cartItems.stream()
                .map(CartItem::getTotalPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        cart.setTotalPrice(selectedSubtotal);
        cartRepo.save(cart);

        log.info("[ORDER] createOrder: re-stamped {} basket line(s) for cart {} — {} -> {}; nothing rose, "
                        + "so the checkout is charged at the live figures rather than refused",
                outcome.moved().size(), cart.getId(), outcome.stampedTotal(), outcome.liveTotal());
    }

    /**
     * Refuses a basket holding a line that is no longer on sale to consumers: switched off, removed,
     * quote-only, or priced at nothing.
     *
     * <p>Add-to-cart refuses these too, but a line can already be sitting in a basket when its listing
     * changes. It used to be said here that the stock guards would stop such a line, but those only
     * look at variant lines, so every other one went through at the price it was stamped with. The
     * message names the item, because the basket does not mark it and the shopper has to find it.
     *
     * <p>A line with no store predates stores being stamped on lines. There is no listing to judge it
     * by, and an old basket must not start failing over that.
     */
    private void refuseLinesOffSale(List<CartItem> cartItems, CartLinePricing.Basket basket) {
        for (CartItem line : cartItems) {
            if (line.getStoreId() == null) {
                continue;
            }
            StoreProduct listing = basket.listingFor(line);
            if (listing == null || !listing.isOnConsumerSale() || productGone(line.getProduct())) {
                UUID productId = line.getProduct().getId();
                String name = resolveEnglishProductNamesById(List.of(productId))
                        .getOrDefault(productId, line.getProduct().getSku());
                log.info("[ORDER] createOrder: refusing cart {}: line {} (product {}) is no longer on sale",
                        line.getCart() == null ? null : line.getCart().getId(), line.getId(), productId);
                throw new IllegalStateException("\"" + name + "\" is no longer available to buy. Please "
                        + "remove it from your basket and place your order again.");
            }
        }
    }

    private static boolean productGone(Product product) {
        return "DELETED".equals(product.getStatus()) || product.getDeletedAt() != null;
    }

    /**
     * What the basket was quoted at, and what the same lines price at right now.
     *
     * <p>Read-only on purpose, and shared by both callers for exactly that reason: the pre-capture
     * path acts on this (correct the lines, or refuse), the post-capture path may only record it. One
     * measurement, two policies — so the difference an anomaly reports can never be a different
     * difference from the one a checkout would have refused over.
     *
     * <p>Costs ONE query for the whole basket, on the checkout path as on the cart path.
     *
     * @param now one instant for the whole basket, so two lines cannot straddle the second a sale ends
     */
    private CheckoutRepricing.Outcome quotedVersusLive(List<CartItem> cartItems, Instant now) {
        return quotedVersusLive(cartItems, CartLinePricing.liveListings(storeProductRepo, cartItems), now);
    }

    private CheckoutRepricing.Outcome quotedVersusLive(List<CartItem> cartItems,
                                                       CartLinePricing.Basket basket, Instant now) {
        List<CheckoutRepricing.Line> lines = new ArrayList<>(cartItems.size());
        for (CartItem item : cartItems) {
            CartLinePricing.Priced live = basket.priceFor(item, now);
            lines.add(new CheckoutRepricing.Line(item.getId(),
                    item.getProduct() != null ? item.getProduct().getSku() : null,
                    item.getQuantity(), item.getUnitPrice(), item.getOriginalUnitPrice(),
                    live == null ? null : live.unitPrice(),
                    live == null ? null : live.originalUnitPrice()));
        }
        return CheckoutRepricing.decide(lines);
    }

    /**
     * Creates a "Buy Now" order for a SINGLE product without disturbing the user's
     * persistent cart. We build a throwaway, single-item cart (separate from the
     * active cart), mark it CHECKED_OUT, and run it through the exact same {@link
     * #createOrder} pipeline — so pricing, stock, promo, and payment behave
     * identically to a normal checkout. The user's real cart is never touched, and
     * the ephemeral cart is cleared on payment success like any other.
     */
    @Transactional
    public OrderResponse createBuyNowOrder(UUID userId, UUID authCredentialId, BuyNowOrderRequest req) {
        // Block ordering for accounts pending deletion — they must recover their account first.
        accountStatusValidator.requireActiveAccount(userId);

        if (req.getProductId() == null || req.getStoreId() == null) {
            throw new IllegalArgumentException("productId and storeId are required");
        }
        int quantity = (req.getQuantity() != null && req.getQuantity() > 0) ? req.getQuantity() : 1;

        StoreProduct storeProduct = storeProductRepo
                .findByStore_IdAndProduct_IdAndIsActiveTrue(req.getStoreId(), req.getProductId())
                .filter(StoreProduct::isOnConsumerSale)
                .orElseThrow(() -> new IllegalArgumentException("Product is not available in the selected store"));

        Product product = storeProduct.getProduct();
        if (product == null || productGone(product)) {
            throw new IllegalArgumentException("Product not found");
        }

        String storeCountry = storeProduct.getStore().getCountry().getCode();
        String storeCurrency = storeProduct.getStore().getCountry().getCurrency();

        UserProfiles profile = userProfileRepo.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("User profile not found"));

        // Same single-country purchase rule as add-to-cart: you can browse other
        // countries but only buy from stores in your selected country.
        String userCountry = profile.getSelectedCountryCode();
        if (userCountry != null && !userCountry.isBlank() && !isSameCountry(storeCountry, userCountry)) {
            throw new IllegalArgumentException(
                    "You can only purchase products from stores in your selected country (" + userCountry + ").");
        }

        // Resolve the discounted store price in the store's native currency (same as
        // CartService.addItem). No variant: matches the product-detail Buy Now flow,
        // and createOrder only decrements stock for variant items.
        // One instant, not two: the price and the "was" figure are two separate questions about the
        // same discount, so a sale expiring between them would charge the full price and still strike
        // through a "was" figure above it. Buy Now prices at the moment of ordering and is already
        // coherent — what it charges is what the sale says right now, with no basket to go stale.
        Instant pricedAt = Instant.now();
        CartLinePricing.Priced priced = CartLinePricing.price(storeProduct, pricedAt);
        BigDecimal unitPrice = priced.unitPrice();
        BigDecimal originalUnitPrice = priced.originalUnitPrice();

        AuthCredentials credential = authCredentialRepository.findById(authCredentialId)
                .orElseThrow(() -> new IllegalArgumentException("Auth credential not found"));

        // Every Buy Now builds a FRESH ephemeral cart, so createOrder's cartId-keyed reuse can
        // never match a prior attempt: without this sweep, each retry after a failed or abandoned
        // payment would strand another PENDING_PAYMENT order — holding the promo reservation
        // hostage and sinking display stock nothing ever returns. Supersede this user's pending
        // orders born from a spent buy-now cart (ABANDONED marks exactly those) for the SAME
        // product+store, inside this transaction, before the new order claims stock and promo.
        for (Order prior : orderRepo.findAllByUserIdAndStatusOrderByCreatedAtDesc(
                userId, OrderStatus.PENDING_PAYMENT)) {
            if (prior.getCartId() == null) continue;
            Cart priorCart = cartRepo.findById(prior.getCartId()).orElse(null);
            if (priorCart == null || priorCart.getStatus() != Cart.CartStatus.ABANDONED) continue;
            List<OrderItem> priorItems = prior.getItems();
            if (priorItems.size() == 1
                    && req.getProductId().equals(priorItems.get(0).getProductId())
                    && req.getStoreId().equals(priorItems.get(0).getStoreId())) {
                supersedeStaleOrder(prior, prior.getCartId());
            }
        }

        // Ephemeral, single-item cart — NOT the user's active cart.
        //
        // CHECKED_OUT from the moment it is constructed, and never ACTIVE for even one statement.
        // `new Cart(credential)` defaults to ACTIVE, and this used to be saved in that state and
        // flipped afterwards — which meant the INSERT itself carried status=ACTIVE. The shopper
        // already has an ACTIVE cart (loading the cart page creates one), and V17's
        // ux_cart_active_per_credential allows exactly one per credential, so that INSERT was
        // refused: Buy Now died with "A record with the same unique value already exists" for
        // anyone who had ever opened their cart. That is the unique-constraint error reported on
        // the checkout page.
        //
        // It also has to be CHECKED_OUT before createOrder runs in any case — createOrder refuses
        // a cart in any other state — so there was never a reason for the ACTIVE moment.
        Cart cart = new Cart(credential);
        cart.setStatus(Cart.CartStatus.CHECKED_OUT);
        cart.setCountryCode(storeCountry);
        cart.setCurrency(storeCurrency);
        cart.setTotalPrice(unitPrice.multiply(BigDecimal.valueOf(quantity)));
        cart = cartRepo.save(cart);

        CartItem item = new CartItem(cart, product, null, quantity, unitPrice, req.getStoreId());
        item.setOriginalUnitPrice(originalUnitPrice);
        cartItemRepo.save(item);

        // Reuse the tested order pipeline (address/country checks, pricing, promo,
        // shipping, stock, payment integration) on the ephemeral cart.
        CreateOrderRequest orderReq = new CreateOrderRequest();
        orderReq.setCartId(cart.getId());
        orderReq.setAddressId(req.getAddressId());
        // Carried through, or "Buy Now, collect from store" reaches resolveFulfilment with no
        // store and is refused with "Please choose a store to pick up from" — the pickup option
        // worked from the cart and nowhere else.
        orderReq.setPickupStoreId(req.getPickupStoreId());
        orderReq.setDeliveryMethod(req.getDeliveryMethod());
        orderReq.setPaymentMethod(req.getPaymentMethod());
        orderReq.setShippingFee(req.getShippingFee());
        orderReq.setCouponCode(req.getCouponCode());

        OrderResponse response = createOrder(userId, authCredentialId, orderReq);

        // The ephemeral cart has served its purpose. Mark it ABANDONED so it is
        // never resumed as the user's active cart — findOrCreateActiveCart only
        // resumes CHECKED_OUT carts, never ABANDONED ones — which would otherwise
        // merge this single-product checkout into their real shopping cart on a
        // failed/abandoned payment. It's still cleared by cartId on payment success.
        //
        // Read again rather than written through the reference above. A cash order has already cleared
        // this cart: that bulk delete detaches everything in the session and the cart is saved through
        // a merged copy, so the instance held here carries the old version and writing it would be
        // refused as a conflict, failing a Buy Now that had already succeeded.
        cartRepo.findById(cart.getId()).ifPresent(spent -> {
            spent.setStatus(Cart.CartStatus.ABANDONED);
            cartRepo.save(spent);
        });

        return response;
    }

    // =========================================================================
    // Payment event listener
    // =========================================================================

    /**
     * Listens for PaymentSucceededEvent published by PaymentService.
     * Runs in a new transaction AFTER the payment transaction has committed to SUCCESS,
     * so order-creation failures never roll back the payment status.
     *
     * Two paths:
     * 1. Pre-created order: appOrderId is set → transition PENDING_PAYMENT → PAID.
     * 2. Cart-first flow: appOrderId is null, cartId is set → create the order from the cart,
     *    auto-determine delivery method, mark PAID, clear the cart, back-fill appOrderId.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPaymentSucceeded(PaymentSucceededEvent event) {
        log.info("[ORDER] PaymentSucceededEvent received: transactionId={}", event.getTransactionId());
        PaymentTransaction tx = paymentTransactionRepo.findById(event.getTransactionId())
                .orElse(null);
        if (tx == null) {
            log.warn("[ORDER] No PaymentTransaction found for id={}", event.getTransactionId());
            return;
        }

        if (tx.getAppOrderId() != null) {
            // Path 1 — the order exists. Resolve, classify, and make sure EVERY reachable state
            // ends in a written record. The old shape — `if (PENDING_PAYMENT) { ... }` with no
            // else — is how a payment settling after a cancellation vanished: money captured, no
            // log, no refund, and the reconciler scanning only PENDING_PAYMENT never saw it.
            Order order = orderRepo.findById(tx.getAppOrderId()).orElse(null);
            if (order == null) {
                paymentAnomalyService.recordAndAlert(
                        com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.ORPHANED_NO_ORDER,
                        tx, tx.getAppOrderId(), null,
                        "SUCCESS payment references a missing order row", "LISTENER");
                return;
            }

            // Webhooks, manual recovery and both scheduler replicas may race. Re-read the
            // order under a lock before deciding whether its paid effects have already run.
            lockCartOf(order);
            entityManager.refresh(order, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);

            var classification = com.buyology.ecommerce.payment.service.PaymentAnomalyService.classify(
                    order.getStatus(),
                    tx.getId().equals(order.getPaymentTransactionId()),
                    isPaidAmountSufficient(order, tx),
                    // A supplier: the extra query runs only on the anomaly branch, never on the
                    // happy path every payment takes.
                    () -> paymentAnomalyService.settledByAnotherSuccessfulPayment(order.getId(), tx.getId()));

            switch (classification.outcome()) {
                case ALREADY_APPLIED -> log.info(
                        "[ORDER] Payment {} already settled order {} ({}); duplicate event ignored.",
                        tx.getId(), order.getId(), order.getStatus());
                case ANOMALY -> {
                    // Durable evidence FIRST (REQUIRES_NEW, its own connection), so it survives
                    // whatever this transaction does next. Then a tracking line so the order's own
                    // history shows the money event.
                    paymentAnomalyService.recordAndAlert(classification.kind(), tx, order.getId(),
                            order.getStatus(),
                            "paid " + tx.getAmount() + " " + tx.getCurrency() + " while the order was "
                                    + order.getStatus() + " (total " + order.getTotalAmount() + " "
                                    + order.getCurrency() + ")", "LISTENER");
                    appendTrackingEvent(order, order.getStatus(),
                            "Payment " + tx.getId() + " (" + tx.getAmount() + " " + tx.getCurrency()
                                    + ") arrived while the order was " + order.getStatus()
                                    + " — flagged for payment review",
                            null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
                    orderRepo.save(order);
                }
                case APPLY -> applySettledPayment(order, tx, event);
            }
        } else if (tx.getCartId() != null) {

            // Path 2 — cart-first flow
            log.info("[ORDER] Cart-first flow: cartId={}", tx.getCartId());
            Cart cart = cartRepo.findById(tx.getCartId()).orElse(null);
            if (cart != null) {
                cartRepo.lockForEdit(cart);
            }

            // If already cleared, the cart items list will be empty
            if (cart == null || cart.getStatus() == Cart.CartStatus.ABANDONED) {
                log.info("[ORDER] Cart {} already processed or ABANDONED.", tx.getCartId());
                return;
            }

            List<CartItem> cartItems = cartItemRepo.findByCartIdAndSelectedTrue(cart.getId());
            if (cartItems.isEmpty()) {
                log.warn("[ORDER] Cart has no items: cartId={}", cart.getId());
                return;
            }

            // Parse address, shipping fee, delivery method, and pickup store from transaction metadata
            UUID addressId = null;
            UUID pickupStoreId = null;
            BigDecimal shippingFee = BigDecimal.ZERO;
            DeliveryMethod metaDeliveryMethod = null;
            try {
                if (tx.getMetadata() != null) {
                    log.info("[ORDER] Transaction metadata: {}", tx.getMetadata());
                    JsonNode meta = objectMapper.readTree(tx.getMetadata());
                    if (meta.has("addressId")) addressId = UUID.fromString(meta.get("addressId").asText());
                    if (meta.has("pickupStoreId")) pickupStoreId = UUID.fromString(meta.get("pickupStoreId").asText());
                    if (meta.has("shippingFee")) shippingFee = new BigDecimal(meta.get("shippingFee").asText());
                    if (meta.has("deliveryMethod")) {
                        metaDeliveryMethod = DeliveryMethod.fromValue(meta.get("deliveryMethod").asText());
                    }
                } else {
                    log.warn("[ORDER] Transaction metadata is null: txId={}", tx.getId());
                }
            } catch (Exception e) {
                log.warn("[ORDER] Failed to parse transaction metadata: {}", e.getMessage());
            }

            boolean isPickup = metaDeliveryMethod == DeliveryMethod.PICKUP;

            if (cart.getAuthCredential() == null) {
                log.warn("[ORDER] Cart has no authCredential: cartId={}", cart.getId());
                return;
            }
            UUID userId = cart.getAuthCredential().getUserId();
            UUID authCredentialId = cart.getAuthCredential().getId();
            if (userId == null || authCredentialId == null) {
                log.warn("[ORDER] Missing userId={} or authCredentialId={}", userId, authCredentialId);
                return;
            }

            // Transition cart to CHECKED_OUT so createOrder's status guard passes
            if (cart.getStatus() != Cart.CartStatus.CHECKED_OUT) {
                cart.setStatus(Cart.CartStatus.CHECKED_OUT);
                cartRepo.save(cart);
            }

            CreateOrderRequest req = new CreateOrderRequest();
            req.setCartId(tx.getCartId());

            // Carry the coupon from an order-first order already standing on this cart. Paymob's
            // metadata never carries couponCode, so without this the stricter CheckoutIdentity
            // would read "coupon removed", supersede a discounted order, rebuild it at full price
            // — and the underpayment check would then flag the customer's own correct payment.
            orderRepo.findFirstByCartIdAndStatusIn(tx.getCartId(), List.of(OrderStatus.PENDING_PAYMENT))
                    .ifPresent(pending -> req.setCouponCode(pending.getCouponCode()));

            if (isPickup) {
                if (pickupStoreId == null) {
                    log.warn("[ORDER] PICKUP order but pickupStoreId is null — cannot create order. metadata={}", tx.getMetadata());
                    return;
                }
                req.setDeliveryMethod(DeliveryMethod.PICKUP);
                req.setPickupStoreId(pickupStoreId);
                req.setShippingFee(BigDecimal.ZERO);
            } else {
                if (addressId == null) {
                    log.warn("[ORDER] addressId is null — cannot create order. metadata={}", tx.getMetadata());
                    return;
                }
                UserAddress address = addressRepo.findById(addressId).orElse(null);
                if (address == null) {
                    log.warn("[ORDER] UserAddress not found: addressId={}", addressId);
                    return;
                }

                // Use delivery method from metadata if the frontend sent it, BUT only trust
                // EXPRESS when the address has lat/lng — without coordinates we cannot route
                // to the courier backend. Fall back to resolveDeliveryMethod otherwise.
                boolean addressHasCoordinates = address.getLatitude() != null && address.getLongitude() != null;
                DeliveryMethod deliveryMethod = (metaDeliveryMethod != null && (metaDeliveryMethod != DeliveryMethod.EXPRESS || addressHasCoordinates))
                        ? metaDeliveryMethod
                        : resolveDeliveryMethod(cartItems, address);
                req.setAddressId(addressId);
                req.setDeliveryMethod(deliveryMethod);
                req.setShippingFee(shippingFee);
            }

            // What the customer was quoted, against what the same basket prices at NOW — measured
            // BEFORE the order is built, because building it is what stops the cart being the record
            // of the quote.
            //
            // The gap this lives in is real and not small: the gateway captured the money, and this
            // AFTER_COMMIT listener runs seconds to minutes later (webhooks retry). A discount can
            // expire or start inside it, or an admin can edit a price. Whichever way it moved, the
            // quoted total is what the order is built from — createOrder is called AFTER_CAPTURE, so
            // re-pricing neither refuses nor rewrites it — and the difference is recorded below as an
            // anomaly for a human to settle. Nothing here may be allowed to decide anything: the money
            // is taken and the only reversible thing left is the customer's order.
            CheckoutRepricing.Outcome divergence = quotedVersusLive(cartItems, Instant.now());

            // The money is already captured at this point — this flow settles first and builds the
            // order from the cart afterwards — so NOTHING escaping order creation may be allowed to
            // propagate unrecorded. Throwing here rolls this transaction back and leaves a captured
            // payment with no order and no record that anything went wrong: the customer is charged,
            // sees a confirmation, and nothing ships. Recorded as an anomaly instead, in the same queue
            // and with the same reasoning as the underpayment branch below. STOCK_UNAVAILABLE
            // auto-refunds, because no order exists and the money unambiguously bought nothing.
            OrderResponse orderResponse;
            try {
                orderResponse = createOrder(userId, authCredentialId, req, CapturePhase.AFTER_CAPTURE);
            } catch (InsufficientStockException e) {
                log.error("[ORDER] Cart-first order for tx {} cannot be created — the units are gone ({}). "
                                + "The payment is already captured; recording it for refund.",
                        tx.getId(), e.describeForLog());
                paymentAnomalyService.recordAndAlert(
                        com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.STOCK_UNAVAILABLE,
                        tx, null, null,
                        "cart-first: payment settled but the order could not be created — "
                                + e.describeForLog(), "LISTENER");
                // RETHROWN, not swallowed. createOrder is called here by plain self-invocation, so its
                // @Transactional is not a boundary — it runs inside THIS method's transaction. A cart
                // with two lines can therefore have taken units for the first before the second was
                // refused, and returning normally would COMMIT that partial take. Worse, the loop
                // throws before order.setStockReservedAt(...) is reached, and StockReservationService
                // refuses to return units for an order that never recorded reserving any — so those
                // units would be unreachable by every restore path there is, permanently. The same
                // commit would also persist a truncated order with no tracking history and a promo
                // reservation nothing will ever release.
                //
                // Rethrowing rolls all of that back. The anomaly survives because it is written on its
                // own connection (PaymentAnomalyService.insert is REQUIRES_NEW, for exactly this
                // reason), so the refund still happens and the event infrastructure logs the throw.
                throw e;
            } catch (RuntimeException e) {
                // The backstop, and the reason it is a catch-all rather than a list of types: the
                // invariant is about the MONEY, not about which exception carries the news. A captured
                // payment must never end with no order and no record, so anything at all escaping
                // createOrder leaves evidence on its way out.
                //
                // A CartPriceChangedException is what came through here unhandled — thrown by
                // re-pricing inside this very transaction, rolling it back, and leaving the customer
                // charged for an order that was never written and never alerted on. Re-pricing no
                // longer refuses after capture (see CapturePhase), so that particular throw is gone;
                // the branch stays because the next one will not announce itself either.
                //
                // Rethrown for the same reason the stock branch is: a partial take must roll back.
                // ORDER_CREATION_FAILED deliberately does NOT auto-refund — the cause is unknown by
                // definition and a webhook retry may build the order a minute later, so an automatic
                // refund here would race that retry.
                log.error("[ORDER] Cart-first order for tx {} could not be created: {}. The payment is "
                                + "already captured; recording it for review.",
                        tx.getId(), e.toString());
                paymentAnomalyService.recordAndAlert(
                        com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.ORDER_CREATION_FAILED,
                        tx, null, null,
                        "cart-first: payment settled but building the order threw — "
                                + e.getClass().getSimpleName() + ": " + e.getMessage(), "LISTENER");
                throw e;
            }

            // Transition immediately to PAID — unless the amount actually paid does not
            // cover the order total computed server-side from the cart (amount tampering).
            Order order = orderRepo.findById(orderResponse.getId()).orElse(null);
            if (order != null) {
                if (!isPaidAmountSufficient(order, tx)) {
                    log.error("[ORDER] Underpayment detected for cart-first order {} (tx {}): paid {} {} < order total {} {}. "
                                    + "Leaving order in PENDING_PAYMENT for manual review.",
                            order.getId(), tx.getId(), tx.getAmount(), tx.getCurrency(),
                            order.getTotalAmount(), order.getCurrency());
                    // "Manual review" is only real if a review queue holds it. The order id is
                    // passed explicitly — the tx back-fill has not run yet at this point.
                    paymentAnomalyService.recordAndAlert(
                            com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.UNDERPAID,
                            tx, order.getId(), order.getStatus(),
                            "cart-first: paid " + tx.getAmount() + " " + tx.getCurrency()
                                    + " against an order total of " + order.getTotalAmount() + " "
                                    + order.getCurrency(), "LISTENER");
                    appendTrackingEvent(order, order.getStatus(),
                            "Underpaid — payment " + tx.getId() + " does not cover the order total; "
                                    + "flagged for payment review",
                            null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
                    orderRepo.save(order);
                } else {
                    transitionTo(order, OrderStatus.PAID);
                    order.setPaymentTransactionId(event.getTransactionId());
                    order.setPaidAt(Instant.now());
                    appendTrackingEvent(order, OrderStatus.PAID, "Payment confirmed",
                            null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
                    orderRepo.save(order);
                    // Record promo redemption now that the order is actually paid.
                    recordPromoUsageOnPaid(order);
                    // Notify suppliers + superadmins of the new paid order.
                    notifyNewOrder(order);
                    // Email the customer their order confirmation (climate/SDG content).
                    sendOrderConfirmationEmailFor(order);
                    // Hand off to downstream integrations (ERPNext sales order + invoice).
                    eventPublisher.publishEvent(new OrderPaidEvent(order.getId()));
                }

                // The price moved under a payment that had already been taken. The order stands at the
                // quoted total — that is settled above and is not in question here — but somebody has
                // to be told, because the difference is money and it falls both ways:
                //
                //   * a sale STARTED in the gap: the customer paid more than the shop is now asking,
                //     and may be owed the difference. Before this was recorded, the code rewrote the
                //     order down to the sale price instead and kept the overpayment silently — no log,
                //     no anomaly, nothing a customer could ever be shown.
                //   * a sale ENDED in the gap: the shop honoured a price it no longer advertises, which
                //     is the right answer and still worth knowing about.
                //
                // Recorded AFTER the order exists, so the record names it; and after the underpayment
                // branch, because a payment that does not cover its order is the more urgent finding
                // and only one anomaly per transaction is ever recorded. If that guard swallows this
                // one, the ERROR log and the order's own tracking line below still carry it.
                //
                // On the TOTALS, not on anythingMoved(), and only here: a line can now "move" because
                // its struck-through was-figure changed while the charged price did not, and a
                // display correction is not a payment anomaly. What needs a human is a difference in
                // what the basket costs.
                if (divergence.stampedTotal().compareTo(divergence.liveTotal()) != 0) {
                    String detail = "cart-first: the basket priced " + divergence.stampedTotal()
                            + " when the payment was captured and " + divergence.liveTotal()
                            + " when the order was built (" + divergence.moved().size()
                            + " line(s) moved, " + divergence.risen().size() + " of them up). The order "
                            + "stands at the quoted total; the difference needs a decision.";
                    log.error("[ORDER] Price moved during the payment window for cart-first order {} "
                            + "(tx {}): {}", order.getId(), tx.getId(), detail);
                    paymentAnomalyService.recordAndAlert(
                            com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.PRICE_CHANGED_AFTER_CAPTURE,
                            tx, order.getId(), order.getStatus(), detail, "LISTENER");
                    appendTrackingEvent(order, order.getStatus(),
                            "Prices moved between payment and order creation (" + divergence.stampedTotal()
                                    + " -> " + divergence.liveTotal() + "); charged at the quoted total "
                                    + "and flagged for payment review",
                            null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
                    orderRepo.save(order);
                }
            }

            // Back-fill the transaction so future queries can find the order
            tx.setAppOrderId(orderResponse.getId());
            paymentTransactionRepo.save(tx);

            // Courier-backend integration disabled — orders are now managed
            // entirely by admin from the dashboard.
            // if (order != null && order.getDeliveryMethod() == DeliveryMethod.EXPRESS) {
            //     pushToCourier(order);
            // }

            // Clear cart items and mark cart ABANDONED so the customer can start fresh
            cartCheckoutCleanupService.clearOrderedItems(cart.getId());
        }
    }

    /**
     * Defense-in-depth amount reconciliation: confirm the amount actually paid (the
     * HMAC-verified transaction) covers the order's authoritative server-side total,
     * net of any B2B credit already applied. See {@link com.buyology.ecommerce.payment.service.PaidAmountPolicy}.
     */
    private boolean isPaidAmountSufficient(Order order, PaymentTransaction tx) {
        return paidAmountPolicy.covers(order, tx);
    }


    /**
     * Takes the row lock of the cart an order came from, for a caller about to lock that order.
     *
     * <p>Settling an order ends by clearing its cart. Checkout runs the other way round, holding the
     * cart while it supersedes the order standing on it, so taking the order first would have the two
     * waiting on each other. The cart always comes first: see {@code CartRowLock}. A shopper's own
     * cart request can wait behind a settlement as a result; only that shopper, and only briefly.
     */
    private void lockCartOf(Order order) {
        if (order.getCartId() != null) {
            cartRepo.findById(order.getCartId()).ifPresent(cartRepo::lockForEdit);
        }
    }

    /**
     * The happy path, verbatim from before the classification existed: promote to PAID and run
     * every paid-order side effect.
     */
    private void applySettledPayment(Order order, PaymentTransaction tx, PaymentSucceededEvent event) {
        transitionTo(order, OrderStatus.PAID);
        order.setPaymentTransactionId(event.getTransactionId());
        order.setPaidAt(Instant.now());
        appendTrackingEvent(order, OrderStatus.PAID, "Payment confirmed",
                null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
        orderRepo.save(order);

        // Record promo redemption now that the order is actually paid.
        recordPromoUsageOnPaid(order);

        // Notify suppliers (owning items) + superadmins of the new paid order.
        notifyNewOrder(order);

        // Email the customer their order confirmation (climate/SDG content).
        sendOrderConfirmationEmailFor(order);

        // Hand off to downstream integrations (ERPNext sales order + invoice).
        // Listeners run after this transaction commits, so a slow or failing
        // integration can never affect the order or the payment.
        eventPublisher.publishEvent(new OrderPaidEvent(order.getId()));

        // Clear the cart safely (idempotent)
        if (order.getCartId() != null) {
            cartCheckoutCleanupService.clearOrderedItems(order.getCartId());
        }
    }

    /**
     * Listens for PaymentFailedEvent published by PaymentService.
     * Transitions the matching order (if any) to FAILED status. The cart is
     * left untouched so the customer can retry payment without losing items.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPaymentFailed(PaymentFailedEvent event) {
        log.info("[ORDER] PaymentFailedEvent received: transactionId={} reason={}",
                event.getTransactionId(), event.getReason());

        PaymentTransaction tx = paymentTransactionRepo.findById(event.getTransactionId())
                .orElse(null);
        if (tx == null) {
            log.warn("[ORDER] No PaymentTransaction found for id={}", event.getTransactionId());
            return;
        }

        if (tx.getAppOrderId() == null) {
            log.info("[ORDER] PaymentFailedEvent has no appOrderId — cart-first flow, no order to update.");
            return;
        }

        orderRepo.findById(tx.getAppOrderId()).ifPresent(order -> {
            if (order.getStatus() == OrderStatus.PENDING_PAYMENT
                    || order.getStatus() == OrderStatus.PROCESSING) {
                transitionTo(order, OrderStatus.FAILED);
                order.setPaymentTransactionId(event.getTransactionId());
                String reason = event.getReason() != null ? event.getReason() : "Payment failed";
                appendTrackingEvent(order, OrderStatus.FAILED, reason,
                        null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
                orderRepo.save(order);
                // The order can never be paid now, so the code it was holding goes back. Without
                // this a customer whose card was declined would have burned their own single-use
                // code on an order that charged them nothing.
                //
                // Deliberately unguarded and in this transaction. If the release fails, the FAILED
                // status must fail with it: an order still sitting at PENDING_PAYMENT has not
                // finished, and one that is payable while its code has been given away is exactly
                // the double redemption the reservation exists to prevent.
                promoCodeService.releaseReservation(order.getId());
                log.info("[ORDER] Order {} transitioned to FAILED.", order.getId());
            }
        });
    }


    @SuppressWarnings("unused") // kept for future re-enable of courier-backend integration
    private void pushToCourier(Order order) {
        if (order == null) return;
        
        CourierOrderRequest courierReq = new CourierOrderRequest();
        courierReq.setOrderId(order.getId());
        courierReq.setCustomerId(order.getUserId());
        courierReq.setRecipientFirstName(order.getRecipientFirstName());
        courierReq.setRecipientLastName(order.getRecipientLastName());
        courierReq.setRecipientPhone(order.getRecipientPhone());
        courierReq.setAddressLine1(order.getAddressLine1());
        courierReq.setAddressLine2(order.getAddressLine2());
        courierReq.setCity(order.getCity());
        courierReq.setCountry(order.getCountry());
        courierReq.setDeliveryLatitude(order.getDeliveryLatitude());
        courierReq.setDeliveryLongitude(order.getDeliveryLongitude());
        courierReq.setTotalAmount(order.getTotalAmount());
        courierReq.setShippingFee(order.getShippingFee());
        courierReq.setCurrency(order.getCurrency());
        
        // Use the first item's storeId — EXPRESS orders come from one store
        order.getItems().stream()
                .filter(i -> i.getStoreId() != null)
                .findFirst()
                .ifPresent(i -> courierReq.setStoreId(i.getStoreId()));
        
        log.info("[ORDER] Pushing order {} to courier backend.", order.getId());
        courierServiceClient.pushOrder(courierReq);
    }

    /**
     * Returns EXPRESS if every cart item's store has an active location within
     * the 30-minute delivery radius of the given address, otherwise REGULAR.
     * Also validates that all items are in the same country as the delivery address.
     *
     * <p>The ONE place an order can come out as EXPRESS, which is why the kill switch lives here
     * rather than in the UI. Every route funnels through it: a client posting
     * {@code deliveryMethod=EXPRESS} is re-validated through this method, an omitted method is
     * resolved by it, and the Paymob webhook's method — which comes out of transaction metadata the
     * client wrote, and is therefore not to be trusted — ends up back here via createOrder. Hiding the
     * button closes none of those; closing this closes all of them.
     *
     * <p>The enum, its converter and the courier's EXPRESS-only order list are all left alone: orders
     * placed while 30-minute delivery was on still have to load, display and be tracked.
     */
    private DeliveryMethod resolveDeliveryMethod(List<CartItem> cartItems, UserAddress address) {
        if (!expressEnabled) {
            return DeliveryMethod.REGULAR;
        }
        if (address.getLatitude() == null || address.getLongitude() == null) {
            return DeliveryMethod.REGULAR;
        }

        String deliveryCountry = address.getCountry();
        // Without a delivery country we can't assert store-country parity → fall back to
        // REGULAR instead of throwing a spurious "same country" error on a valid order.
        if (deliveryCountry == null || deliveryCountry.isBlank()) {
            return DeliveryMethod.REGULAR;
        }
        boolean allMatchCountry = cartItems.stream()
                .allMatch(item -> storeProductRepo.findByStore_IdAndProduct_IdAndIsActiveTrue(item.getStoreId(), item.getProduct().getId())
                        .map(sp -> sp.getStore() != null
                                && sp.getStore().getCountry() != null
                                && sp.getStore().getCountry().getCode() != null
                                && sp.getStore().getCountry().getCode().equalsIgnoreCase(deliveryCountry))
                        .orElse(false));

        if (!allMatchCountry) {
            throw new IllegalArgumentException("All products must be from the same country as the delivery address.");
        }

        List<UUID> expressStoreIds = storeLocationRepo.findStoreIdsWithinRadius(
                address.getLatitude(), address.getLongitude(), THIRTY_MIN_RADIUS_KM);
        Set<UUID> expressSet = new HashSet<>(expressStoreIds);
        boolean allLocal = !cartItems.isEmpty() && cartItems.stream()
                .allMatch(item -> item.getStoreId() != null && expressSet.contains(item.getStoreId()));
        return allLocal ? DeliveryMethod.EXPRESS : DeliveryMethod.REGULAR;
    }

    /**
     * The delivery fee for this order, in the cart's display currency.
     *
     * <p>Method- and country-dependent: 30-minute delivery (our own couriers) and standard delivery
     * are priced differently, and Quiqup's rate applies only where Quiqup actually deliver. See
     * {@link DeliveryFeePolicy}, which both this and the cart read so the fee quoted while shopping
     * cannot drift from the fee charged.
     */
    /**
     * Quote the fees a checkout will actually be charged — REGULAR and EXPRESS through the very
     * same {@link #calculateShippingFee} the order pipeline runs, so the number on the page and
     * the number on the order can never disagree.
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public com.buyology.ecommerce.order.dto.DeliveryQuoteResponse quoteDeliveryFees(
            BigDecimal subtotal, String currency, String deliveryCountry) {
        if (subtotal == null || subtotal.signum() < 0) subtotal = BigDecimal.ZERO;
        String ccy = (currency == null || currency.isBlank()) ? BASE_CURRENCY : currency;
        String country = (deliveryCountry == null || deliveryCountry.isBlank()) ? "UAE" : deliveryCountry;
        BigDecimal subtotalAed = BASE_CURRENCY.equalsIgnoreCase(ccy)
                ? subtotal
                : currencyExchangeService.convert(subtotal, ccy, BASE_CURRENCY);
        BigDecimal thresholdAed = deliveryFeePolicy.freeShippingThresholdAed();
        BigDecimal threshold = BASE_CURRENCY.equalsIgnoreCase(ccy)
                ? thresholdAed
                : currencyExchangeService.convert(thresholdAed, BASE_CURRENCY, ccy);
        return new com.buyology.ecommerce.order.dto.DeliveryQuoteResponse(
                ccy,
                calculateShippingFee(subtotal, ccy, DeliveryMethod.REGULAR, country),
                calculateShippingFee(subtotal, ccy, DeliveryMethod.EXPRESS, country),
                threshold,
                deliveryFeePolicy.qualifiesForFreeDelivery(subtotalAed),
                vatPolicy.appliesTo(country) ? vatPolicy.ratePercent() : null);
    }

    private BigDecimal calculateShippingFee(BigDecimal subtotal, String currency,
                                            DeliveryMethod method, String deliveryCountry) {
        BigDecimal subtotalAed = BASE_CURRENCY.equalsIgnoreCase(currency)
                ? subtotal
                : currencyExchangeService.convert(subtotal, currency, BASE_CURRENCY);
        BigDecimal feeAed = deliveryFeePolicy.feeAed(method, deliveryCountry, subtotalAed);
        if (feeAed.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return BASE_CURRENCY.equalsIgnoreCase(currency)
                ? feeAed
                : currencyExchangeService.convert(feeAed, BASE_CURRENCY, currency);
    }

    private String estimateDeliveryTime(DeliveryMethod method) {
        if (method == DeliveryMethod.PICKUP) {
            return "Ready for pickup within 24 hours";
        } else if (method == DeliveryMethod.EXPRESS) {
            return "Within 30 minutes";
        } else {
            return "2-3 business days"; // Placeholder for regular order estimate
        }
    }

    /** Builds a single-line address for a pickup store branch (snapshotted onto the order). */
    private String buildPickupAddress(StoreLocation branch) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (branch.getBranchName() != null && !branch.getBranchName().isBlank()) parts.add(branch.getBranchName());
        if (branch.getAddress() != null && !branch.getAddress().isBlank()) parts.add(branch.getAddress());
        if (branch.getCity() != null && !branch.getCity().isBlank()) parts.add(branch.getCity());
        if (branch.getCountry() != null && !branch.getCountry().isBlank()) parts.add(branch.getCountry());
        return String.join(", ", parts);
    }

    // =========================================================================
    // Customer queries
    // =========================================================================

    public OrderResponse getOrderForCustomer(UUID orderId, UUID userId) {
        Order order = orderRepo.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        return toOrderResponse(order);
    }

    public Page<OrderSummaryResponse> listCustomerOrders(UUID userId, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return orderRepo.findAllByUserId(userId, pageable).map(this::toSummaryResponse);
    }

    // =========================================================================
    // Admin queries & management
    // =========================================================================

    public OrderResponse getOrderForAdmin(UUID orderId) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        return toOrderResponse(order);
    }

    /**
     * The admin view of an order as the database holds it right now.
     *
     * <p>For answering a status change. With open-in-view on (production's default) the request's
     * persistence context still holds the order as the status change loaded it, while the Quiqup
     * cancel that ran after the commit wrote its outcome through transactions of its own. A plain
     * read would hand back that cached copy — cancel status still PENDING — so this refreshes it
     * from the database first.
     *
     * <p>The plain admin view, without the payment card and proof photos the with-proof read adds:
     * a caller allowed to change a status is not thereby allowed to read those.
     */
    @Transactional(readOnly = true)
    public OrderAdminResponse getFreshOrderForAdmin(UUID orderId) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        entityManager.refresh(order);
        return toAdminOrderResponse(order);
    }

    public OrderAdminResponse getOrderWithProofForAdmin(UUID orderId, UUID adminUserId) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        OrderAdminResponse res = toAdminOrderResponse(order);

        // What paid: the settling transaction's method and masked card tail, so an operator
        // answers "how was this paid?" without a database console.
        if (order.getPaymentTransactionId() != null) {
            paymentTransactionRepo.findById(order.getPaymentTransactionId()).ifPresent(tx -> {
                res.setPaymentMethodType(tx.getMethodType() != null ? tx.getMethodType().name() : null);
                res.setCardLast4(tx.getCardLast4());
                res.setCardBrand(tx.getCardBrand());
            });
        }

        // Prefer admin-uploaded proof images (new flow). Fall back to courier-backend
        // proof only for legacy orders that have a deliveryOrderId set.
        if (order.getPickupProofImageKey() != null) {
            res.setPickupProofImageUrl(contaboObjectService.getPresignedUrl(order.getPickupProofImageKey()));
            res.setPickupProofTakenAt(order.getPickupProofTakenAt());
        }
        if (order.getDropoffProofImageKey() != null) {
            res.setDeliveryProofImageUrl(contaboObjectService.getPresignedUrl(order.getDropoffProofImageKey()));
            res.setDeliveryProofTakenAt(order.getDropoffProofTakenAt());
        }

        boolean adminProofPresent = order.getPickupProofImageKey() != null || order.getDropoffProofImageKey() != null;

        if (!adminProofPresent && order.getDeliveryMethod() == DeliveryMethod.EXPRESS && order.getDeliveryOrderId() != null) {
            try {
                org.springframework.http.ResponseEntity<String> proofRes =
                        courierServiceClient.getDeliveryProof(order.getDeliveryOrderId(), adminUserId.toString());

                if (proofRes.getStatusCode().is2xxSuccessful() && proofRes.getBody() != null) {
                    JsonNode proofJson = objectMapper.readTree(proofRes.getBody());
                    res.setPickupProofImageUrl(contaboObjectService.getPresignedCourierUrl(proofJson.path("pickupImageUrl").asText(null)));
                    if (proofJson.has("pickupPhotoTakenAt")) {
                        res.setPickupProofTakenAt(Instant.parse(proofJson.get("pickupPhotoTakenAt").asText()));
                    }
                    res.setDeliveryProofImageUrl(contaboObjectService.getPresignedCourierUrl(proofJson.path("imageUrl").asText(null)));
                    res.setDeliveryProofSignatureUrl(contaboObjectService.getPresignedCourierUrl(proofJson.path("signatureUrl").asText(null)));
                    res.setDeliveredTo(proofJson.path("deliveredTo").asText(null));
                    if (proofJson.has("photoTakenAt")) {
                        res.setDeliveryProofTakenAt(Instant.parse(proofJson.get("photoTakenAt").asText()));
                    }
                }
            } catch (Exception e) {
                log.warn("[ORDER-ADMIN] Failed to fetch delivery proof for order {}: {}", orderId, e.getMessage());
                // Don't fail the whole request if proof fetch fails
            }
        }

        return res;
    }

    public Page<OrderSummaryResponse> listAllOrders(OrderStatus status, DeliveryMethod deliveryMethod,
                                                     UUID storeId, UUID supplierId, int page, int size) {
        return listAllOrders(status, deliveryMethod, storeId, supplierId, null, null, null, page, size);
    }

    /** {@link #listAllOrders(OrderStatus, DeliveryMethod, UUID, UUID, java.time.LocalDate, java.time.LocalDate, String, int, int)} without a search. */
    public Page<OrderSummaryResponse> listAllOrders(OrderStatus status, DeliveryMethod deliveryMethod,
                                                     UUID storeId, UUID supplierId,
                                                     java.time.LocalDate from, java.time.LocalDate to,
                                                     int page, int size) {
        return listAllOrders(status, deliveryMethod, storeId, supplierId, from, to, null, page, size);
    }

    /**
     * The search as the order list query takes it: trimmed, lower case, inner runs of spaces made one,
     * a leading "#" (as the dashboard prints order numbers) dropped; {@code ""} for no search. Capped at
     * 100 characters. LIKE's {@code _} and {@code %} are left in: they only widen the match a little
     * (an {@code _} still matches itself), and removing them would break emails like first_last@….
     */
    static String orderSearchTerm(String search) {
        if (search == null) return "";
        String q = search.trim().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
        if (q.startsWith("#")) q = q.substring(1).trim();
        return q.length() > 100 ? q.substring(0, 100) : q;
    }

    /** Stand-ins for an open end of the admin list's date window (older/newer than any order). */
    static final Instant ORDERS_OPEN_START = Instant.parse("1970-01-01T00:00:00Z");
    static final Instant ORDERS_OPEN_END = Instant.parse("9999-01-01T00:00:00Z");

    /**
     * The admin order list, newest first.
     *
     * <p>{@code from}/{@code to} filter on the order's creation time as whole UTC days, both inclusive —
     * the same days the revenue and sales reports use. Either may be null for an open end.
     *
     * <p>{@code search} matches the order number (the start of the order id, with or without "#"),
     * the recipient's name or phone, and the customer's name, email or phone; see
     * {@link OrderRepository#findAllWithFilters}.
     *
     * <p>Not scoped to the caller: whoever passes the endpoint's guard sees every store's orders unless
     * {@code storeId} is given.
     *
     * @throws IllegalArgumentException (400) when {@code from} is after {@code to}
     */
    public Page<OrderSummaryResponse> listAllOrders(OrderStatus status, DeliveryMethod deliveryMethod,
                                                     UUID storeId, UUID supplierId,
                                                     java.time.LocalDate from, java.time.LocalDate to,
                                                     String search, int page, int size) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        Instant createdFrom = from != null
                ? from.atStartOfDay(java.time.ZoneOffset.UTC).toInstant() : ORDERS_OPEN_START;
        Instant createdBefore = to != null
                ? to.plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant() : ORDERS_OPEN_END;
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return toSummaryPage(orderRepo.findAllWithFilters(
                status, deliveryMethod, storeId, supplierId, createdFrom, createdBefore,
                orderSearchTerm(search), pageable));
    }

    /** Orders containing the given supplier's items — for the supplier portal orders view. */
    public Page<OrderSummaryResponse> listOrdersForSupplier(UUID supplierId, OrderStatus status, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return toSummaryPage(orderRepo.findBySupplierId(supplierId, status, pageable));
    }

    /**
     * Maps a page of orders to summaries, enriching each with the customer's name + email. Names/emails
     * are batch-loaded for the whole page (two queries total) to avoid an N+1 across list rows.
     */
    private Page<OrderSummaryResponse> toSummaryPage(Page<Order> orders) {
        List<UUID> userIds = orders.getContent().stream()
                .map(Order::getUserId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();

        Map<UUID, Users> usersById = userIds.isEmpty() ? Map.of()
                : userRepo.findAllById(userIds).stream()
                    .collect(java.util.stream.Collectors.toMap(Users::getId, u -> u, (a, b) -> a));

        Map<UUID, String> emailByUserId = new java.util.HashMap<>();
        if (!userIds.isEmpty()) {
            for (var c : authCredentialRepository.findByUserIdIn(userIds)) {
                String email = c.getEmail();
                if (email != null && !email.isBlank()) emailByUserId.putIfAbsent(c.getUserId(), email);
            }
        }

        Map<UUID, String> profilePhoneByUserId = new java.util.HashMap<>();
        if (!userIds.isEmpty()) {
            for (UserProfiles p : userProfileRepo.findByUserIdIn(userIds)) {
                UUID uid = p.getUser() != null ? p.getUser().getId() : null;
                String phone = p.getPhoneNumber();
                if (uid != null && phone != null && !phone.isBlank()) profilePhoneByUserId.putIfAbsent(uid, phone);
            }
        }

        Map<UUID, String> paymentPhoneByOrderId = new java.util.HashMap<>();
        List<UUID> orderIds = orders.getContent().stream().map(Order::getId).toList();
        if (!orderIds.isEmpty()) {
            for (Object[] row : paymentTransactionRepo.findOrderContactPhonesForOrders(orderIds)) {
                paymentPhoneByOrderId.putIfAbsent((UUID) row[0], (String) row[1]);
            }
        }

        return orders.map(o -> {
            OrderSummaryResponse res = toSummaryResponse(o);
            Users u = o.getUserId() != null ? usersById.get(o.getUserId()) : null;
            // Prefer the account name; fall back to the order's recipient snapshot.
            String firstName = u != null ? u.getFirstName() : null;
            String lastName  = u != null ? u.getLastName()  : null;
            if (isBlank(firstName) && isBlank(lastName)) {
                firstName = o.getRecipientFirstName();
                lastName  = o.getRecipientLastName();
            }
            res.setCustomerFirstName(firstName);
            res.setCustomerLastName(lastName);
            if (o.getUserId() != null) res.setCustomerEmail(emailByUserId.get(o.getUserId()));
            // Prefer the account profile phone; fall back to the order's recipient snapshot.
            String phone = o.getUserId() != null ? profilePhoneByUserId.get(o.getUserId()) : null;
            res.setCustomerPhone(firstNonBlank(phone, o.getRecipientPhone(), paymentPhoneByOrderId.get(o.getId())));
            return res;
        });
    }

    /**
     * Admin status update — enforces the state machine and applies side effects
     * (milestone timestamps, courier assignment, carrier info via AdminTrackingUpdateRequest).
     */
    @Transactional
    public OrderResponse adminUpdateStatus(UUID orderId, UUID adminUserId, AdminStatusUpdateRequest req) {
        // Saying PAID is saying the money is in: it stamps paidAt, and isMoneyCollected() answers from
        // that. The money's own routes are the payment listeners, the reconciler and the credit and
        // bank transfer flows. This is the one route that stays for a person, for a bank transfer that
        // has to be corrected by hand, and it is a superadmin's alone: holding order:status:update is
        // permission to move parcels, not to declare that somebody has paid.
        if (req.getStatus() == OrderStatus.PAID && !com.buyology.ecommerce.common.utils.SecurityUtils.isSuperAdmin()) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only a superadmin can mark an order paid by hand");
        }

        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        validateTransition(order, req.getStatus());
        OrderStatus statusBefore = order.getStatus();

        if (req.getStatus() == OrderStatus.PAID) {
            log.warn("[ORDER] Order {} marked PAID by hand by superadmin {}: {}",
                    orderId, adminUserId, req.getNotes());
        }

        // Assign courier when moving to COURIER_ASSIGNED (legacy flow)
        if (req.getStatus() == OrderStatus.COURIER_ASSIGNED && req.getCourierUserId() != null) {
            order.setCourierUserId(req.getCourierUserId());
        }

        // Capture cancellation reason from admin/customer
        if (req.getStatus() == OrderStatus.CANCELLED && req.getCancellationReason() != null) {
            order.setCancellationReason(req.getCancellationReason());
        }

        transitionTo(order, req.getStatus());

        // The durability hinge of the courier-cancel design: the INTENT to stop the Quiqup job is
        // written in the same transaction that cancels the order, so a replica dying between the
        // commit and the after-commit callback still leaves a row the retry job will find. Without
        // this the crash window silently reverts to the old behaviour — refund out, courier still
        // driving.
        if (req.getStatus() == OrderStatus.CANCELLED
                && order.getQuiqupOrderId() != null && !order.getQuiqupOrderId().isBlank()
                && order.getQuiqupCancelStatus() == null) {
            order.setQuiqupCancelStatus("PENDING");
            order.setQuiqupCancelRequestedAt(Instant.now());
        }

        appendTrackingEvent(order, req.getStatus(), req.getNotes(),
                null, null, null, adminUserId, "ADMIN");

        Order saved = orderRepo.save(order);
        recordActivity(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_STATUS_CHANGE, orderId, saved,
                com.buyology.ecommerce.activity.service.ActivityChanges.of().change("status", statusBefore, req.getStatus()),
                firstPresent(req.getStatus() == OrderStatus.CANCELLED ? req.getCancellationReason() : null, req.getNotes()));
        // Fire notifications ONLY after the status change is durably committed — otherwise a
        // constraint failure at flush/commit rolls the status back while the customer has
        // already been emailed/pushed (the exact "email sent but status didn't update" bug).
        runAfterCommit(() -> {
            if (saved.getStatus() == OrderStatus.CANCELLED) {
                // Stop the courier BEFORE any money moves. An admin cancellation is authoritative,
                // so the order stays CANCELLED whatever Quiqup says — only the money leg is gated
                // on the courier being verifiably stopped. No transaction is open here (the
                // committed one is still bound to the thread but does nothing), and the cancel
                // service does its own writes in REQUIRES_NEW.
                //
                // First in this callback, not after the broadcast: one exception ends the whole
                // callback, and a WebSocket hiccup must not be what leaves a courier driving. Caught
                // here for the same reason the other way round: the PENDING intent is committed, so
                // the retry job finishes a cancel that failed, but nothing would re-send the
                // customer's notification.
                try {
                    var courier = quiqupCancelService.cancelForOrder(saved.getId(), req.getCancellationReason());
                    selfProvider.getObject().applyCancellationSideEffects(
                            saved, req.getCancellationReason(), courier.refundAllowed());
                } catch (Exception e) {
                    log.error("[ORDER] Cancel of order {} could not stop the courier or settle the money "
                            + "yet; the Quiqup cancel retry job will: {}", saved.getId(), e.getMessage(), e);
                }
            }
            broadcastStatusUpdate(saved, null);
            notifyCustomerStatus(saved);
        });

        return toOrderResponse(saved);
    }

    /**
     * Tries again to stop the Quiqup job of a cancelled order, on an admin's request.
     *
     * <p>The automatic path gives up after a few attempts, and a refusal or "too late" is final
     * for it. This is the way back: typically the admin has cancelled the job in Quiqup's own
     * dashboard, and pressing retry re-reads it, confirms the stop, and releases what was held
     * (the stock, and for a prepaid order the refund) exactly as the retry job would have.
     *
     * <p>Not {@code @Transactional}: it makes HTTP calls, and every write inside is its own short
     * transaction.
     */
    public com.buyology.ecommerce.quiqup.service.QuiqupCancelService.CancelResult retryQuiqupCancel(UUID orderId) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        if (order.getStatus() != OrderStatus.CANCELLED) {
            // Stopping the courier of an order that is still live would strand its parcel.
            throw new IllegalStateException("Order " + orderId + " is " + order.getStatus()
                    + ", not CANCELLED; its Quiqup job is left alone");
        }
        if (!quiqupCancelService.rearm(orderId)) {
            // Already confirmed (whoever confirmed it released the money then) or no job at all:
            // report that, without asking Quiqup or releasing anything a second time.
            return quiqupCancelService.cancelForOrder(orderId, order.getCancellationReason());
        }
        var result = quiqupCancelService.cancelForOrder(orderId, order.getCancellationReason());
        // Released here only when THIS call confirmed the stop. "Already confirmed" means another
        // caller (the retry job) got there in between and released it; a job created after the
        // cancel never had anything held back.
        if (result.refundAllowed()
                && !com.buyology.ecommerce.quiqup.service.QuiqupCancelService.ALREADY_CONFIRMED.equals(result.detail())
                && !com.buyology.ecommerce.quiqup.service.QuiqupCancelService.jobCreatedAfterCancel(order)) {
            selfProvider.getObject().applyCancellationSideEffects(order, order.getCancellationReason(), true);
        }
        return result;
    }

    @SuppressWarnings("unused") // kept for future re-enable of courier-backend integration
    private void publishOrderCancelledEvent(UUID orderId, String reason) {
        OrderCancelledEvent event = new OrderCancelledEvent(orderId, reason, Instant.now());
        try {
            outboxEventRepository.save(OutboxEvent.builder()
                    .exchange(DeliveryRabbitMQConfig.ECOMMERCE_EXCHANGE)
                    .routingKey(DeliveryRabbitMQConfig.ORDER_DELIVERY_CANCELLED_KEY)
                    .payload(objectMapper.writeValueAsString(event))
                    .eventVersion(1)
                    .build());
            log.info("[ORDER] Cancellation queued in outbox for courier — orderId={}", orderId);
        } catch (JsonProcessingException e) {
            log.error("[ORDER] Failed to serialize OrderCancelledEvent for orderId={}: {}", orderId, e.getMessage(), e);
        }
    }

    /**
     * Admin tracking update — sets carrier details for regular shipments
     * and adds a tracking history entry.
     */
    @Transactional
    public OrderResponse adminAddTracking(UUID orderId, UUID adminUserId, AdminTrackingUpdateRequest req) {
        // Tracking records where a parcel is. It is not a second way into the two statuses that are
        // about money: PAID belongs to adminUpdateStatus and the payment paths, and this method runs
        // none of what a cancellation has to do, so CANCELLED here left a paid order dead with no
        // refund, no credit returned and no courier stopped.
        if (req.getStatus() == OrderStatus.PAID) {
            throw new IllegalArgumentException("An order cannot be marked paid from its tracking.");
        }
        if (req.getStatus() == OrderStatus.CANCELLED) {
            throw new IllegalArgumentException(
                    "An order cannot be cancelled from its tracking. Update its status instead, "
                    + "so the refund and stock are handled.");
        }

        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        validateTransition(order, req.getStatus());

        // Require tracking code when shipping
        if (req.getStatus() == OrderStatus.SHIPPED
                && order.getDeliveryMethod() == DeliveryMethod.REGULAR
                && (req.getTrackingCode() == null || req.getTrackingCode().isBlank())) {
            throw new IllegalArgumentException(
                    "trackingCode is required when marking a REGULAR as SHIPPED");
        }

        var trackingChanges = com.buyology.ecommerce.activity.service.ActivityChanges.of()
                .change("status", order.getStatus(), req.getStatus())
                .change("trackingCode", order.getTrackingCode(),
                        req.getTrackingCode() != null ? req.getTrackingCode() : order.getTrackingCode())
                .change("carrier", order.getCarrierName(),
                        req.getCarrierName() != null ? req.getCarrierName() : order.getCarrierName());
        if (req.getTrackingCode() != null) order.setTrackingCode(req.getTrackingCode());
        if (req.getCarrierName() != null)  order.setCarrierName(req.getCarrierName());

        transitionTo(order, req.getStatus());

        appendTrackingEvent(order, req.getStatus(), req.getNotes(),
                null, null, req.getLocationDescription(), adminUserId, "ADMIN");

        Order saved = orderRepo.save(order);
        recordActivity(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_STATUS_CHANGE, orderId, saved,
                trackingChanges, req.getNotes());
        runAfterCommit(() -> broadcastStatusUpdate(saved, null));
        return toOrderResponse(saved);
    }

    // =========================================================================
    // Admin proof uploads (pickup / dropoff photos)
    // =========================================================================

    public enum ProofType { PICKUP, DROPOFF }

    /**
     * Stores a pickup or drop-off proof photo for an order. Admin uploads only.
     * Returns the updated admin response with a fresh presigned URL.
     */
    @Transactional
    public OrderAdminResponse adminUploadProof(UUID orderId, UUID adminUserId,
                                                ProofType type,
                                                org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Proof image file is required");
        }

        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        com.buyology.ecommerce.common.utils.FileValidationUtils.CustomerImage checked =
                com.buyology.ecommerce.common.utils.FileValidationUtils.inspectCustomerImage(file);
        String objectKey = String.format("orders/%s/%s-%s.%s",
                order.getId(),
                type.name().toLowerCase(),
                UUID.randomUUID(),
                checked.extension());
        contaboObjectService.uploadFile(objectKey, file, checked.contentType());

        Instant now = Instant.now();
        if (type == ProofType.PICKUP) {
            order.setPickupProofImageKey(objectKey);
            order.setPickupProofTakenAt(now);
        } else {
            order.setDropoffProofImageKey(objectKey);
            order.setDropoffProofTakenAt(now);
        }

        appendTrackingEvent(order, order.getStatus(),
                type == ProofType.PICKUP ? "Pickup proof uploaded" : "Drop-off proof uploaded",
                null, null, null, objectKey, adminUserId, "ADMIN");

        Order saved = orderRepo.save(order);
        return getOrderWithProofForAdmin(saved.getId(), adminUserId);
    }

    // =========================================================================
    // Customer order cancellation
    // =========================================================================

    /**
     * Allows a customer to cancel their own order while it is still cancellable.
     *
     * <p>Deliberately NOT {@code @Transactional}: when the order has been handed to Quiqup, the
     * courier must be verifiably stopped BEFORE we cancel anything — and that is an HTTP call of up
     * to the configured timeout, which must not hold a pooled connection. The cancellation itself
     * happens in {@link #applyCustomerCancellation}, reached through the proxy so its
     * {@code @Transactional} actually applies.
     *
     * <p>Ordering is the whole point. Cancel-first-ask-later is the bug this replaces: the refund
     * went out while the courier kept driving, and the customer kept the goods and the money.
     *
     * @param reason   readable English prose shown back to the customer on their order timeline
     * @param feedback the same cancellation as structured answers, for counting rather than reading;
     *                 null for an admin cancellation or a client that has not shipped the
     *                 questionnaire, and null behaves exactly as this method did before it existed
     */
    public OrderResponse customerCancelOrder(UUID orderId, UUID userId, String reason,
                                             JsonNode feedback) {
        Order order = orderRepo.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        // The cheap guard first, so an obviously-too-late cancel fails instantly with the usual
        // message and never pays the courier round-trip.
        if (!isCustomerCancellable(order.getStatus())) {
            throw new IllegalStateException(
                    "This order can no longer be cancelled — it is already on its way to you.");
        }

        boolean dispatched = order.getQuiqupOrderId() != null && !order.getQuiqupOrderId().isBlank();
        if (needsCourierConfirmation(order.getStatus(), dispatched)) {
            throw new IllegalStateException(HANDED_OVER_MESSAGE);
        }
        var courier = dispatched
                ? quiqupCancelService.cancelForOrder(orderId, reason)
                : new com.buyology.ecommerce.quiqup.service.QuiqupCancelService.CancelResult(
                        com.buyology.ecommerce.quiqup.service.QuiqupCancelService.Outcome.NOTHING_TO_CANCEL,
                        "never dispatched");

        switch (courier.outcome()) {
            case CONFIRMED, NOTHING_TO_CANCEL -> { /* safe to proceed */ }
            case REFUSED_TOO_LATE -> throw new IllegalStateException(
                    "This order can no longer be cancelled — the courier has already collected it. "
                    + "Refuse the delivery at the door, or start a return once it arrives.");
            case UNCONFIRMED, NEEDS_HUMAN -> {
                if (quiqupCancelService.strictCustomerPreflight()) {
                    // Nothing has been written, so "try again in a minute" is completely clean.
                    throw new IllegalStateException(
                            "We could not reach the courier to stop this delivery. Nothing has been "
                            + "changed — please try again in a minute.");
                }
                // Cancel-anyway mode: commit the cancellation, withhold the refund, and let the
                // retry job resolve the courier. transitionTo withholds the stock for the same
                // evidence, so nothing is sellable while the parcel may still be moving.
            }
        }

        try {
            return selfProvider.getObject().applyCustomerCancellation(orderId, userId, reason, feedback, courier);
        } catch (RuntimeException e) {
            if (dispatched && courier.refundAllowed()) {
                // The courier is stopped but the order could not be cancelled (a concurrent admin
                // move inside the HTTP window). Three facts now disagree — job cancelled, order
                // live, stock held — and only a human can re-dispatch.
                log.error("[QUIQUP] Cancelled Quiqup job {} but order {} could not be cancelled — "
                        + "the job needs re-dispatching by hand", order.getQuiqupOrderId(), orderId, e);
                alertSuperadmins(orderId, "Quiqup job cancelled but order still live",
                        "Order " + orderId + ": the courier was stopped but the cancellation failed. "
                        + "Re-dispatch or cancel by hand.");
            }
            throw e;
        }
    }

    /**
     * The transactional half of a customer cancellation. Public and proxy-invoked only — call it
     * through {@code selfProvider} or the {@code @Transactional} silently does not apply.
     *
     * @param preflight what the courier pre-flight concluded; decides whether money may move
     */
    @Transactional
    public OrderResponse applyCustomerCancellation(UUID orderId, UUID userId, String reason,
                                                   JsonNode feedback,
                                                   com.buyology.ecommerce.quiqup.service.QuiqupCancelService.CancelResult preflight) {
        Order order = orderRepo.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        // Re-checked inside the transaction: the pre-flight window is long enough for a concurrent
        // admin move, and the guard outside was only ever the cheap first pass.
        if (!isCustomerCancellable(order.getStatus())) {
            throw new IllegalStateException(
                    "This order can no longer be cancelled — it is already on its way to you.");
        }
        // Re-checked for the same reason: the order may have been handed over during the pre-flight.
        if (preflight.outcome() == com.buyology.ecommerce.quiqup.service.QuiqupCancelService.Outcome.NOTHING_TO_CANCEL
                && needsCourierConfirmation(order.getStatus(), false)) {
            throw new IllegalStateException(HANDED_OVER_MESSAGE);
        }
        validateTransition(order, OrderStatus.CANCELLED);

        order.setCancellationReason(reason);
        // The structured half of the same answer. The codec cleans, caps and stamps it, and returns
        // null for anything it cannot use — including a serialization failure — so nothing about the
        // questionnaire can fail a cancellation the customer has already been told is happening.
        // The tracking note below is deliberately still built from `reason` alone: it is rendered to
        // the customer, and this document is for the dashboard.
        order.setCancellationFeedback(CancellationFeedbackCodec.toStoredJson(feedback));
        transitionTo(order, OrderStatus.CANCELLED);
        appendTrackingEvent(order, OrderStatus.CANCELLED,
                reason != null ? reason : "Cancelled by customer",
                null, null, null, userId, "CUSTOMER");

        Order saved = orderRepo.save(order);
        boolean refundAllowed = preflight.refundAllowed();
        runAfterCommit(() -> {
            broadcastStatusUpdate(saved, null);
            selfProvider.getObject().applyCancellationSideEffects(saved, reason, refundAllowed);
        });
        return toOrderResponse(saved);
    }

    static final String HANDED_OVER_MESSAGE = "This order has already been handed to the courier or is waiting "
            + "for collection, so it cannot be cancelled here. Please contact support and we will stop it "
            + "and refund you once it is back with us.";

    /**
     * Whether cancelling from this status needs a courier partner to confirm the stop first.
     *
     * <p>From these statuses the goods may already have left. With a Quiqup job, its cancel pre-flight is
     * that confirmation. Without one (store pickup, a market Quiqup does not serve, a job Quiqup refused)
     * nothing could confirm it, and the cancellation refunded at once while the parcel kept moving, so
     * the customer could keep both. Those now go through support, who refund once the goods are back.
     */
    @SuppressWarnings("deprecation") // legacy statuses kept for historical orders
    static boolean needsCourierConfirmation(OrderStatus status, boolean dispatchedToQuiqup) {
        if (dispatchedToQuiqup || status == null) {
            return false;
        }
        return switch (status) {
            case READY_FOR_PICKUP, IN_COURIER, COURIER_ASSIGNED, PICKED_UP -> true;
            default -> false;
        };
    }

    /** Statuses a customer is still allowed to cancel from (before the order leaves for delivery). */
    @SuppressWarnings("deprecation") // legacy statuses kept for historical orders
    private boolean isCustomerCancellable(OrderStatus status) {
        return switch (status) {
            case PENDING_PAYMENT, PAID, PACKAGING, READY_FOR_PICKUP, IN_COURIER,
                 PROCESSING, COURIER_ASSIGNED, PICKED_UP -> true;
            default -> false; // IN_TRANSIT, SHIPPED, DELIVERED, CANCELLED, FAILED
        };
    }

    /** Records the order's promo redemption — called once the order becomes PAID. */
    private void recordPromoUsageOnPaid(Order order) {
        if (order.getPromoCodeId() == null) return;
        try {
            promoCodeService.recordUsage(order.getPromoCodeId(), order.getId(),
                    order.getUserId(), order.getDiscount());
        } catch (Exception e) {
            log.warn("[ORDER] Failed to record promo usage for paid order {}: {}", order.getId(), e.getMessage());
        }
    }

    /**
     * On cancellation of a paid order: return any B2B credit, auto-initiate a refund of the charged
     * amount, and email the customer. Best-effort — failures are logged, never block the
     * cancellation. No-op for unpaid (PENDING_PAYMENT) orders.
     *
     * <p><strong>Must be invoked after the cancellation commits, never inside its transaction.</strong>
     * Everything here is irreversible from the database's point of view: money leaves through Paymob,
     * credit lands in a wallet, mail goes out. Running it inside the transaction meant any later
     * failure — a constraint at flush, a mapping error in the response — rolled the status back to
     * PAID while the refund was already on its way, leaving an order that is fully refunded, still
     * shippable, and looks untouched. Every caller wraps it in {@code runAfterCommit} for that
     * reason, which also swallows failures here rather than letting them undo the cancellation.
     *
     * <p>REQUIRES_NEW, and called through {@code selfProvider} so the annotation is actually honoured.
     * Inside an after-commit callback the finished transaction is still bound to the thread, so a
     * REQUIRED transaction started here would <em>join</em> it — flushing its writes into a session
     * nobody will ever commit and then closing it. The refund would reach Paymob and every row
     * recording it would disappear. The same reasoning is why {@code onPaymentSucceeded} and
     * {@code onPaymentFailed} above are REQUIRES_NEW.
     *
     * <p>{@code refundAllowed} is the courier gate. False means the order's Quiqup job could not be
     * verified as stopped, so everything of value — the gateway refund, the B2B credit, the
     * withheld stock, and the "your money is coming" emails — waits, and a superadmin is alerted
     * instead. The retry job re-invokes this with {@code true} once Quiqup confirms. Paths with no
     * courier involvement pass {@code true} unconditionally.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void applyCancellationSideEffects(Order order, String reason, boolean refundAllowed) {
        String email = customerEmail(order);
        String name = customerName(order);
        String orderNo = order.getId().toString();

        boolean refunded = false;
        BigDecimal refundAmount = null;
        String refundCurrency = null;

        if (!refundAllowed) {
            // The courier gate. False means the Quiqup job carrying this order's parcel could not
            // be verified as stopped: the parcel may be moving toward the customer right now, and
            // paying the money back while it does is the double loss this gate exists to prevent.
            // Everything of VALUE below waits — the refund, the B2B credit, the "your money is
            // coming" emails, and the stock. The retry job re-runs this with refundAllowed=true
            // once Quiqup confirms; REFUSED_TOO_LATE and NEEDS_HUMAN land on a superadmin instead.
            log.error("[ORDER] NOT auto-refunding cancelled order {} — the Quiqup job {} was not "
                    + "confirmed cancelled (quiqupCancelStatus={}). The parcel may still be moving; "
                    + "a human or the retry job decides the money.",
                    order.getId(), order.getQuiqupOrderId(), order.getQuiqupCancelStatus());
        } else {
            // The credit leg, which nothing used to return. See CreditReturnService.
            //
            // Guarded because it can genuinely throw — WalletService.addCredit raises
            // NoSuchElementException for a member with no wallet row — and unguarded it took the
            // gateway refund and both customer emails down with it, silently, from inside an
            // after-commit callback. A credit line needing a manual correction is a support
            // ticket; a cancelled order that was never refunded is the customer's money.
            try {
                creditReturnService.returnForCancelledOrder(order.getId(), order.getCreditApplied());
            } catch (Exception e) {
                log.error("[ORDER] Could not return B2B credit for cancelled order {} — needs manual "
                        + "correction: {}", order.getId(), e.getMessage(), e);
            }

            // Stock that transitionTo withheld because the courier was not yet confirmed stopped.
            // This runs in a REQUIRES_NEW transaction AFTER the cancellation committed, so there is
            // no outer lock to self-block on, and stockRestoredAt keeps it exactly-once — for the
            // common paths (customer pre-flight, partner-confirmed) the release already happened
            // inside transitionTo and this is a no-op.
            try {
                orderRepo.findById(order.getId()).ifPresent(stockReservationService::releaseForOrder);
            } catch (Exception e) {
                log.error("[ORDER] Could not release withheld stock for cancelled order {}: {}",
                        order.getId(), e.getMessage(), e);
            }
        }

        // Give back a promo code this order was only holding. A code it actually spent stays spent:
        // that order was paid, the customer got the discount, and the refund settles it in money.
        // Deliberately NOT behind the courier gate — a reservation is bookkeeping, not value handed
        // to the customer, and the stale-order and payment-failed paths depend on it always firing.
        //
        // The independent variant, because this runs after the cancellation has committed: joining
        // would let a failure here mark the surrounding transaction rollback-only, and catching it
        // would then surface as an UnexpectedRollbackException that mentions nothing about promos.
        try {
            promoCodeService.releaseReservationIndependently(order.getId());
        } catch (Exception e) {
            log.warn("[ORDER] Could not release the promo reservation held by cancelled order {}: {}",
                    order.getId(), e.getMessage());
        }

        if (refundAllowed && order.getCancelRefundInitiatedAt() != null) {
            // A cheap short-circuit and an audit trail, NOT the double-refund guard — that stays
            // RefundClaimStore, which counts SUCCESS and PENDING refunds before any HTTP reaches
            // Paymob. This just keeps a retried side-effect pass from re-sending the email pair.
            log.info("[ORDER] Cancellation refund already initiated for order {} at {}; skipping",
                    order.getId(), order.getCancelRefundInitiatedAt());
        } else if (refundAllowed && order.getPaymentTransactionId() != null) {
            try {
                PaymentTransaction tx = paymentTransactionRepo.findById(order.getPaymentTransactionId()).orElse(null);
                if (tx != null && (tx.getStatus() == com.buyology.ecommerce.payment.enums.PaymentStatus.SUCCESS
                        || tx.getStatus() == com.buyology.ecommerce.payment.enums.PaymentStatus.PARTIALLY_REFUNDED)) {
                    var req = new com.buyology.ecommerce.payment.dto.RefundRequest();
                    req.setTransactionId(tx.getId());
                    req.setAmount(tx.getAmount());
                    req.setReason("Order " + order.getId() + " cancelled");
                    paymentServiceProvider.getObject().initiateRefund(req);
                    refunded = true;
                    refundAmount = tx.getAmount();
                    refundCurrency = tx.getCurrency();
                    // Stamped in this REQUIRES_NEW transaction, so a retried pass sees it.
                    orderRepo.findById(order.getId()).ifPresent(o -> {
                        o.setCancelRefundInitiatedAt(Instant.now());
                        orderRepo.save(o);
                    });
                    log.info("[ORDER] Auto-refund initiated for cancelled order {}", order.getId());
                }
            } catch (Exception e) {
                log.warn("[ORDER] Auto-refund on cancel failed for order {} — needs manual refund: {}",
                        order.getId(), e.getMessage());
            }
        }

        if (!refundAllowed) {
            // The customer must NOT be told their order is cancelled and their money is coming
            // while a courier may still be carrying the parcel. A person makes contact instead.
            alertSuperadmins(order.getId(), "Cancelled order awaiting courier confirmation",
                    "Order " + orderNo + " is cancelled but its Quiqup job is not confirmed stopped. "
                    + "Refund and customer contact are on hold.");
            return;
        }

        if (email != null) {
            try { emailService.sendOrderCancelledEmail(email, name, orderNo, reason); }
            catch (Exception e) { log.warn("[ORDER] order-cancelled email failed for {}: {}", order.getId(), e.getMessage()); }
            if (refunded && refundAmount != null) {
                try { emailService.sendRefundInitiatedOnCancelEmail(email, name, orderNo, refundAmount.toPlainString(), refundCurrency); }
                catch (Exception e) { log.warn("[ORDER] refund-initiated email failed for {}: {}", order.getId(), e.getMessage()); }
            }
        }

        // Superadmins learn about every real cancellation — exactly once: the refund-gated
        // path returned above on its first pass and reaches here only via the retry, and
        // supersede-cancellations never come through this method at all.
        try {
            java.util.Map<String, String> data = java.util.Map.of(
                    "orderId", order.getId().toString(), "type", "ORDER_CANCELLED");
            String body = "Order BUY-" + order.getId().toString().substring(0, 8).toUpperCase()
                    + " was cancelled" + (reason != null && !reason.isBlank() ? ": " + reason : ".");
            userRoleRepository.findUserIdsByRoleName("SUPERADMIN").forEach(uid ->
                    pushService.sendToUser(uid, "Order cancelled", body, "ORDER_CANCELLED", data));
        } catch (Exception e) {
            log.warn("[ORDER] Could not notify superadmins of cancellation {}: {}", order.getId(), e.getMessage());
        }
    }

    /** Push an operational alert to every superadmin. Best-effort; never throws. */
    private void alertSuperadmins(UUID orderId, String title, String body) {
        try {
            java.util.Map<String, String> data = java.util.Map.of(
                    "orderId", orderId.toString(), "type", "ORDER_ATTENTION");
            userRoleRepository.findUserIdsByRoleName("SUPERADMIN").forEach(uid ->
                    pushService.sendToUser(uid, title, body, "ORDER_ATTENTION", data));
        } catch (Exception e) {
            log.warn("[ORDER] Could not alert superadmins about order {}: {}", orderId, e.getMessage());
        }
    }

    private String customerEmail(Order order) {
        if (order.getUserId() == null) return null;
        return authCredentialRepository.findByUserId(order.getUserId()).stream()
                .map(com.buyology.ecommerce.auth.domain.AuthCredentials::getEmail)
                .filter(e -> e != null && !e.isBlank())
                .findFirst().orElse(null);
    }

    /**
     * Populates the customer's name/email/phone on the response so the admin order-detail view can show
     * who placed the order. The account record is often incomplete — email/password signups never set
     * Users.firstName/lastName, and older signups did not store a phone — so we fall back to
     * the order's recipient snapshot (copied from the chosen address at checkout) and then to the
     * customer's default saved address, both of which reliably carry a name and phone.
     */
    private void populateCustomerContact(OrderResponse res, Order order) {
        UUID userId = order.getUserId();
        if (userId == null) return;

        Users user = userRepo.findById(userId).orElse(null);
        String firstName = user != null ? user.getFirstName() : null;
        String lastName  = user != null ? user.getLastName()  : null;

        var creds = authCredentialRepository.findByUserId(userId);
        res.setCustomerEmail(creds.stream()
                .map(com.buyology.ecommerce.auth.domain.AuthCredentials::getEmail)
                .filter(e -> e != null && !e.isBlank())
                .findFirst().orElse(null));
        String authPhone = creds.stream()
                .map(com.buyology.ecommerce.auth.domain.AuthCredentials::getPhoneNumber)
                .filter(p -> p != null && !p.isBlank())
                .findFirst().orElse(null);
        String profilePhone = userProfileRepo.findByUserId(userId)
                .map(UserProfiles::getPhoneNumber)
                .filter(p -> p != null && !p.isBlank())
                .orElse(null);

        // Prefer account phone, then the order's recipient snapshot.
        String phone = firstNonBlank(profilePhone, authPhone, order.getRecipientPhone());
        // Prefer the account name, then the order's recipient snapshot.
        if (isBlank(firstName) && isBlank(lastName)) {
            firstName = order.getRecipientFirstName();
            lastName  = order.getRecipientLastName();
        }

        // Last resort (pickup orders by email/password customers carry no snapshot name/phone):
        // pull from the customer's default saved address.
        if (user != null && ((isBlank(firstName) && isBlank(lastName)) || isBlank(phone))) {
            UserAddress def = addressRepo.findByUserAndIsDefaultTrue(user).orElse(null);
            if (def != null) {
                if (isBlank(firstName) && isBlank(lastName)) {
                    firstName = def.getFirstName();
                    lastName  = def.getLastName();
                }
                if (isBlank(phone)) phone = def.getPhoneNumber();
            }
        }

        if (isBlank(phone)) {
            phone = paymentTransactionRepo.findOrderContactPhones(order.getId(), PageRequest.of(0, 1))
                    .stream().findFirst().orElse(null);
        }
        res.setCustomerFirstName(firstName);
        res.setCustomerLastName(lastName);
        res.setCustomerPhone(phone);
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    private String customerName(Order order) {
        // First name lives on the Users entity (not UserProfiles); the email greets generically
        // when absent, so we keep this dependency-free and return null.
        return null;
    }

    /**
     * Best-effort order-confirmation email (with climate/SDG content) plus its in-app twin, sent once an
     * order is confirmed — either because payment settled or because a cash order was accepted.
     */
    private void sendOrderConfirmationEmailFor(Order order) {
        // The confirmation email has an in-app twin so the storefront bell shows the moment an order is
        // confirmed. A CASH order gets different words, and that distinction is the point: this used to
        // say "Payment confirmed — is paid" to every customer, so somebody who had paid nothing was told
        // their order was settled. A customer who believes that turns the courier away at the door.
        boolean cash = order.isCashOnDelivery() && !order.isMoneyCollected();
        if (order.getUserId() != null) {
            String reference = "BUY-" + order.getId().toString().substring(0, 8).toUpperCase();
            String title = cash ? "Order confirmed" : "Payment confirmed";
            String body = cash
                    ? "Order " + reference + " is confirmed. Please have "
                      + formatMoney(order.getTotalAmount(), order.getCurrency())
                      + " ready to pay when it is delivered."
                    : "Order " + reference + " is paid — we're getting it ready.";
            try {
                pushService.sendToUser(order.getUserId(), title, body, "ORDER_STATUS",
                        java.util.Map.of("orderId", order.getId().toString(), "type", "ORDER_STATUS"));
            } catch (Exception e) {
                log.warn("[ORDER] confirmation notification failed for {}: {}", order.getId(), e.getMessage());
            }
        }
        try {
            String email = customerEmail(order);
            if (email == null) return;

            List<OrderItem> orderItems = order.getItems() != null ? order.getItems() : java.util.List.of();
            // The order item only snapshots SKUs — resolve the English product name to show in the email.
            Map<UUID, String> nameByProductId = resolveEnglishProductNames(orderItems);

            List<com.buyology.ecommerce.common.service.EmailService.OrderEmailItem> lines = new ArrayList<>();
            int deviceCount = 0;
            for (OrderItem it : orderItems) {
                int qty = it.getQuantity() == null ? 0 : it.getQuantity();
                deviceCount += qty;
                String fallbackSku = (it.getVariantSku() != null && !it.getVariantSku().isBlank())
                        ? it.getVariantSku() : it.getProductSku();
                String itemName = it.getProductId() != null ? nameByProductId.get(it.getProductId()) : null;
                if (itemName == null || itemName.isBlank()) itemName = fallbackSku;
                lines.add(new com.buyology.ecommerce.common.service.EmailService.OrderEmailItem(
                        itemName, qty, it.getUnitPrice(), it.getTotalPrice()));
            }

            String orderDate = order.getCreatedAt() != null
                    ? java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy")
                        .withZone(com.buyology.ecommerce.common.utils.BusinessZone.ID).format(order.getCreatedAt())
                    : "";
            String displayNo = "#" + order.getId().toString().substring(0, 8).toUpperCase();
            String orderUrl = storefrontBase() + "/en/orders/" + order.getId();

            emailService.sendOrderConfirmationEmail(
                    email, order.getRecipientFirstName(), displayNo, orderDate, lines, order.getCurrency(),
                    order.getSubtotal(), order.getShippingFee(), order.getDiscount(), order.getTotalAmount(),
                    buildAddressBlock(order), order.getEstimatedDeliveryTime(), deviceCount, orderUrl,
                    cash);
        } catch (Exception e) {
            log.warn("[ORDER] order-confirmation email failed for {}: {}", order.getId(), e.getMessage());
        }
    }

    /**
     * Resolves a display name for each order item's product, preferring the English title and
     * falling back to any available translation. Returns a productId → name map (one bulk query,
     * no Product proxies). Callers fall back to the SKU when a product has no translation.
     */
    private Map<UUID, String> resolveEnglishProductNames(List<OrderItem> items) {
        return resolveEnglishProductNamesById(items.stream()
                .map(OrderItem::getProductId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .collect(java.util.stream.Collectors.toList()));
    }

    private Map<UUID, String> resolveEnglishProductNamesById(List<UUID> productIds) {
        if (productIds.isEmpty()) return java.util.Map.of();

        Map<UUID, String> english = new java.util.HashMap<>();
        Map<UUID, String> fallback = new java.util.HashMap<>();
        for (Object[] row : productTranslationRepository.findTitleRowsByProductIds(productIds)) {
            UUID pid = (UUID) row[0];
            String lang = (String) row[1];
            String title = (String) row[2];
            if (pid == null || title == null || title.isBlank()) continue;
            if ("EN".equalsIgnoreCase(lang)) {
                english.putIfAbsent(pid, title);
            } else {
                fallback.putIfAbsent(pid, title);
            }
        }
        Map<UUID, String> result = new java.util.HashMap<>(fallback);
        result.putAll(english); // English wins over any fallback translation
        return result;
    }

    /**
     * Records that a cash-on-delivery order's money is in hand.
     *
     * <p>Idempotent: a second call returns the order unchanged rather than overwriting who
     * collected it and when. Cash is reconciled against this field, and an admin clicking twice
     * must not rewrite the audit trail.
     *
     * <p>{@link Order#setPaidAt} is stamped alongside, so everything that already reads paidAt —
     * the ERP sync, revenue reporting, the customer's order page — sees a settled order without
     * each of them having to learn about cash. The status is deliberately untouched: a delivered
     * cash order is DELIVERED, not PAID, and forcing it backwards through PAID would be a lie about
     * where the parcel is.
     */
    @Transactional
    public OrderResponse recordCashOnDeliveryCollected(UUID orderId, UUID adminUserId,
                                                       BigDecimal amount, String notes) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (!order.isCashOnDelivery()) {
            throw new IllegalStateException(
                    "This order is not a cash-on-delivery order, so there is no cash to record.");
        }
        if (order.getStatus() == OrderStatus.CANCELLED) {
            throw new IllegalStateException("This order was cancelled; no cash is due on it.");
        }
        if (order.getCodCollectedAt() != null) {
            log.info("[ORDER] Cash for order {} was already recorded at {} by {} — ignoring repeat",
                    orderId, order.getCodCollectedAt(), order.getCodCollectedBy());
            return toOrderResponse(order);
        }

        BigDecimal collected = (amount != null && amount.signum() > 0) ? amount : order.getTotalAmount();
        Instant now = Instant.now();
        order.setCodCollectedAt(now);
        order.setCodCollectedAmount(collected);
        order.setCodCollectedBy(adminUserId);
        order.setPaidAt(now);
        Order saved = orderRepo.save(order);

        // A short-of-the-total collection is not refused — the cash is in the building either way,
        // and refusing to record it would leave the order looking wholly unpaid. It IS flagged,
        // because a shortfall is a real event someone has to chase.
        if (order.getTotalAmount() != null && collected.compareTo(order.getTotalAmount()) < 0) {
            log.warn("[ORDER] Cash collected for order {} is {} {}, short of the {} {} due",
                    orderId, collected, order.getCurrency(), order.getTotalAmount(), order.getCurrency());
        }

        // Booking the cash is the moment a cash order is actually paid, so this is where its promo
        // code is redeemed — the same rule a card order follows at PAID. It was missing entirely: a
        // cash order carrying a single-use code left the code reserved but never redeemed, so it
        // counted against nobody and the reservation was the only thing holding it.
        try {
            recordPromoUsageOnPaid(saved);
        } catch (Exception e) {
            log.error("[ORDER] Cash collected for order {} but the promo redemption was not recorded: {}",
                    orderId, e.getMessage(), e);
        }

        appendTrackingEvent(saved, saved.getStatus(),
                "Cash payment collected: " + collected + " " + saved.getCurrency()
                        + (notes != null && !notes.isBlank() ? " — " + notes : ""),
                null, null, null, adminUserId, "ADMIN");
        recordActivity(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_CASH_COLLECTED, orderId, saved,
                com.buyology.ecommerce.activity.service.ActivityChanges.of()
                        .set("amount", com.buyology.ecommerce.activity.service.ActivityChanges.amount(collected, saved.getCurrency())),
                notes);
        log.info("[ORDER] Cash collection recorded for order {} — {} {} by admin {}",
                orderId, collected, saved.getCurrency(), adminUserId);
        return toOrderResponse(saved);
    }

    /**
     * Resolves a presigned primary-image URL for each order item's product, batched in one query.
     * Prefers the media flagged {@code isPrimary}, else the lowest {@code orderIndex}; uses the
     * thumbnail when available. Returns a productId → URL map (products without media are omitted).
     */
    private Map<UUID, String> resolvePrimaryImageUrls(List<OrderItem> items) {
        List<UUID> productIds = items.stream()
                .map(OrderItem::getProductId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .collect(java.util.stream.Collectors.toList());
        if (productIds.isEmpty()) return java.util.Map.of();

        Map<UUID, ProductMedia> bestByProduct = new java.util.HashMap<>();
        for (ProductMedia m : productMediaRepository.findByProductIdIn(productIds)) {
            UUID pid = m.getProduct() != null ? m.getProduct().getId() : null;
            if (pid == null || m.getUrl() == null || m.getUrl().isBlank()) continue;
            ProductMedia current = bestByProduct.get(pid);
            if (current == null || isBetterPrimary(m, current)) {
                bestByProduct.put(pid, m);
            }
        }

        Map<UUID, String> urls = new java.util.HashMap<>();
        bestByProduct.forEach((pid, m) -> {
            String key = (m.getThumbnailUrl() != null && !m.getThumbnailUrl().isBlank())
                    ? m.getThumbnailUrl() : m.getUrl();
            String url = contaboObjectService.getPresignedUrl(key);
            if (url != null && !url.isBlank()) urls.put(pid, url);
        });
        return urls;
    }

    /** True when {@code candidate} is a better "primary" pick than {@code current} (isPrimary wins, then lower orderIndex). */
    private static boolean isBetterPrimary(ProductMedia candidate, ProductMedia current) {
        boolean candPrimary = Boolean.TRUE.equals(candidate.getIsPrimary());
        boolean currPrimary = Boolean.TRUE.equals(current.getIsPrimary());
        if (candPrimary != currPrimary) return candPrimary;
        int candIdx = candidate.getOrderIndex() == null ? Integer.MAX_VALUE : candidate.getOrderIndex();
        int currIdx = current.getOrderIndex() == null ? Integer.MAX_VALUE : current.getOrderIndex();
        return candIdx < currIdx;
    }

    /** Best-effort per-status fulfilment email (PACKAGING / IN_COURIER / IN_TRANSIT / DELIVERED). */
    private void sendStatusEmailFor(Order order) {
        try {
            String email = customerEmail(order);
            if (email == null) return;
            String displayNo = "#" + order.getId().toString().substring(0, 8).toUpperCase();
            String orderUrl = storefrontBase() + "/en/orders/" + order.getId();
            // For ready-for-pickup, include the store name/address so the customer knows where to collect.
            String pickupLocation = null;
            if (order.getStatus() == OrderStatus.READY_FOR_PICKUP) {
                pickupLocation = java.util.stream.Stream.of(order.getPickupStoreName(), order.getPickupStoreAddress())
                        .filter(s -> s != null && !s.isBlank())
                        .reduce((a, b) -> a + " — " + b).orElse(null);
            }
            emailService.sendOrderStatusEmail(
                    email, order.getRecipientFirstName(), displayNo, order.getStatus().name(), orderUrl, pickupLocation);
        } catch (Exception e) {
            log.warn("[ORDER] order-status email failed for {}: {}", order.getId(), e.getMessage());
        }
    }

    /**
     * An amount as a customer should read it: "AED 249.00".
     *
     * <p>Two scales exist for the same number. {@code BigDecimal.toString()} of a total that came back
     * from Postgres as {@code 249.0000} prints those trailing zeros, and one that arithmetic produced as
     * {@code 249} prints no minor units at all — neither is what somebody counting out cash at the door
     * needs to see. Fixing the scale here means the notification and the e-mail quote the same figure.
     */
    private static String formatMoney(BigDecimal amount, String currency) {
        BigDecimal a = (amount == null ? BigDecimal.ZERO : amount)
                .setScale(2, java.math.RoundingMode.HALF_UP);
        String code = (currency == null || currency.isBlank()) ? "AED" : currency.trim();
        return code + " " + a.toPlainString();
    }

    /** One-line-per-row HTML delivery address built from the order's address snapshot. */
    private String buildAddressBlock(Order order) {
        StringBuilder sb = new StringBuilder();
        // Store pickup: show the branch the customer collects from instead of a delivery address.
        if (order.getDeliveryMethod() == DeliveryMethod.PICKUP) {
            appendAddrPart(sb, "Collect from: " + (order.getPickupStoreName() == null ? "our store" : order.getPickupStoreName()));
            appendAddrPart(sb, order.getPickupStoreAddress());
            return sb.toString();
        }
        String recipient = ((order.getRecipientFirstName() == null ? "" : order.getRecipientFirstName()) + " "
                + (order.getRecipientLastName() == null ? "" : order.getRecipientLastName())).trim();
        appendAddrPart(sb, recipient);
        appendAddrPart(sb, order.getAddressLine1());
        appendAddrPart(sb, order.getAddressLine2());
        String cityLine = java.util.stream.Stream.of(order.getCity(), order.getState(), order.getPostalCode())
                .filter(s -> s != null && !s.isBlank())
                .reduce((a, b) -> a + ", " + b).orElse("");
        appendAddrPart(sb, cityLine);
        appendAddrPart(sb, order.getCountry());
        return sb.toString();
    }

    private void appendAddrPart(StringBuilder sb, String part) {
        if (part != null && !part.isBlank()) {
            sb.append(part.replace("<", "&lt;").replace(">", "&gt;")).append("<br/>");
        }
    }

    // =========================================================================
    // Courier operations
    // =========================================================================

    public List<OrderSummaryResponse> listCourierOrders(UUID courierUserId) {
        return orderRepo.findAllByCourierUserIdAndDeliveryMethod(courierUserId, DeliveryMethod.EXPRESS)
                .stream().map(this::toSummaryResponse).toList();
    }

    /**
     * Courier tracking update — only permitted for EXPRESS orders assigned to the caller.
     * Allowed target statuses: PICKED_UP, IN_TRANSIT, DELIVERED, FAILED.
     */
    @Transactional
    public OrderResponse courierUpdateTracking(UUID orderId, UUID courierUserId,
                                                CourierTrackingUpdateRequest req) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (order.getDeliveryMethod() != DeliveryMethod.EXPRESS) {
            throw new IllegalStateException("Courier tracking is only available for EXPRESS orders");
        }

        if (!courierUserId.equals(order.getCourierUserId())) {
            throw new IllegalStateException("You are not the assigned courier for this order");
        }

        OrderStatus target = req.getStatus();
        if (target != OrderStatus.PICKED_UP
                && target != OrderStatus.IN_TRANSIT
                && target != OrderStatus.DELIVERED
                && target != OrderStatus.FAILED) {
            throw new IllegalArgumentException(
                    "Couriers may only set status to PICKED_UP, IN_TRANSIT, DELIVERED, or FAILED");
        }

        validateTransition(order, target);

        transitionTo(order, target);

        appendTrackingEvent(order, target, req.getNotes(),
                req.getLatitude(), req.getLongitude(),
                req.getLocationDescription(), req.getProofImageUrl(), courierUserId, "COURIER");

        Order saved = orderRepo.save(order);
        broadcastStatusUpdate(saved, req.getProofImageUrl());
        return toOrderResponse(saved);
    }

    // =========================================================================
    // Courier backend event integration
    // =========================================================================

    /**
     * Called when the courier backend sends a {@code delivery.courier.assigned} event.
     * Stores the delivery order ID (for WebSocket tracking URL) and transitions the
     * ecommerce order to COURIER_ASSIGNED if it is still in PAID status.
     */
    @Transactional
    public void onCourierAssigned(UUID ecommerceOrderId, UUID deliveryId, UUID courierId,
                                   String courierName, String courierPhone) {
        orderRepo.findById(ecommerceOrderId).ifPresent(order -> {
            order.setDeliveryOrderId(deliveryId);
            order.setCourierUserId(courierId);
            order.setCourierName(courierName);
            order.setCourierPhone(courierPhone);
            if (order.getStatus() == OrderStatus.PAID) {
                transitionTo(order, OrderStatus.COURIER_ASSIGNED);
                appendTrackingEvent(order, OrderStatus.COURIER_ASSIGNED,
                        "Courier assigned by delivery service",
                        null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
            }
            Order saved = orderRepo.save(order);
            broadcastStatusUpdate(saved, null);
            log.info("[ORDER] Courier assigned: orderId={} courierId={} name='{}'",
                    ecommerceOrderId, courierId, courierName);
        });
    }

    /**
     * Maps a courier-backend {@link DeliveryStatus} name to the corresponding
     * ecommerce {@link OrderStatus} and persists it. No-op for unknown statuses
     * or orders already in a terminal state.
     */
    @SuppressWarnings("deprecation") // legacy statuses kept for historical orders
    @Transactional
    public void syncStatusFromCourier(UUID ecommerceOrderId, String deliveryStatus, String proofImageUrl) {
        log.info("[ORDER-DEBUG] syncStatusFromCourier start: orderId={} status={} proof={}", 
                ecommerceOrderId, deliveryStatus, proofImageUrl);
        OrderStatus target = switch (deliveryStatus) {
            case "COURIER_ASSIGNED",
                 "COURIER_ACCEPTED"       -> OrderStatus.COURIER_ASSIGNED;
            case "PICKED_UP"              -> OrderStatus.PICKED_UP;
            case "ON_THE_WAY"             -> OrderStatus.IN_TRANSIT;
            case "ARRIVED_AT_DESTINATION" -> OrderStatus.IN_TRANSIT;
            case "DELIVERED"              -> OrderStatus.DELIVERED;
            case "FAILED"                 -> OrderStatus.FAILED;
            case "CANCELLED"              -> OrderStatus.CANCELLED;
            default                       -> null;
        };

        if (target == null) return;

        orderRepo.findById(ecommerceOrderId).ifPresent(order -> {
            // Skip if already at target or in a terminal state to avoid duplicate events
            if (order.getStatus() == target) return;
            if (order.getStatus() == OrderStatus.DELIVERED
                    || order.getStatus() == OrderStatus.CANCELLED
                    || order.getStatus() == OrderStatus.FAILED) return;

            // Forward-only guard: courier events must not move the order backwards
            // (e.g. an out-of-order ON_THE_WAY arriving before PICKED_UP). FAILED /
            // CANCELLED are always accepted as terminal courier outcomes.
            boolean terminalOutcome = target == OrderStatus.FAILED || target == OrderStatus.CANCELLED;
            if (!terminalOutcome && courierStatusRank(target) <= courierStatusRank(order.getStatus())) {
                log.warn("[ORDER] Ignoring out-of-order courier status for orderId={}: {} -> {}",
                        ecommerceOrderId, order.getStatus(), target);
                return;
            }

            transitionTo(order, target);
            appendTrackingEvent(order, target, "Synced from courier backend",
                    null, null, null, proofImageUrl, SYSTEM_ACTOR_ID, "SYSTEM");
            orderRepo.save(order);
            log.info("[ORDER] Status synced from courier: orderId={} status={}",
                    ecommerceOrderId, target);
        });
    }

    /**
     * Applies a status a third-party delivery partner reported, under the same guards the courier
     * flow uses.
     *
     * <p>A sibling of {@link #syncStatusFromCourier} rather than a caller of it: that method speaks
     * our own courier service's vocabulary and lands on the deprecated {@code COURIER_ASSIGNED} /
     * {@code PICKED_UP} statuses kept for historical data. A partner integration should map onto
     * the current ones, so it passes the target status in already resolved and this method only
     * decides whether the move is allowed.
     *
     * <p>The guards matter more here than for our own couriers, because webhook deliveries arrive
     * over the public internet, are retried by the sender, and carry no ordering promise: the same
     * event can land twice, and a later one can overtake an earlier one. Terminal states are never
     * moved out of, and nothing may move an order backwards.
     *
     * @param orderId the order the partner is delivering
     * @param target  the status their update implies, already mapped to our vocabulary
     * @param note    what to record on the order's tracking history
     * @return true when the order actually moved
     */
    @Transactional
    public boolean syncStatusFromDeliveryPartner(UUID orderId, OrderStatus target, String note) {
        if (target == null) {
            return false;
        }
        Order order = orderRepo.findById(orderId).orElse(null);
        if (order == null) {
            return false;
        }
        if (order.getStatus() == target) {
            return false;
        }
        if (order.getStatus() == OrderStatus.DELIVERED
                || order.getStatus() == OrderStatus.CANCELLED
                || order.getStatus() == OrderStatus.FAILED) {
            log.warn("[QUIQUP] Ignoring {} for order {} — already terminal at {}",
                    target, orderId, order.getStatus());
            return false;
        }

        boolean terminalOutcome = target == OrderStatus.FAILED || target == OrderStatus.CANCELLED;
        if (!terminalOutcome && courierStatusRank(target) <= courierStatusRank(order.getStatus())) {
            log.warn("[QUIQUP] Ignoring out-of-order status for order {}: {} -> {}",
                    orderId, order.getStatus(), target);
            return false;
        }

        if (target == OrderStatus.CANCELLED) {
            // Quiqup themselves cancelled the job, so the courier is provably stopped — there is
            // nothing to call back at them. Stamped BEFORE transitionTo, because transitionTo's
            // stock gate reads this field: without it a partner-cancelled order would have its
            // units withheld waiting on a confirmation that already happened.
            order.setQuiqupCancelStatus("CONFIRMED_BY_PARTNER");
            order.setQuiqupCancelConfirmedAt(Instant.now());
        }
        transitionTo(order, target);
        appendTrackingEvent(order, target, note, null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
        Order saved = orderRepo.save(order);
        log.info("[QUIQUP] Order {} moved to {} by the delivery partner", orderId, target);

        // Same shape as the courier flow: tell the customer only once the move is committed, so a
        // rolled-back transaction cannot leave them holding a notification for a delivery that did
        // not happen.
        runAfterCommit(() -> {
            broadcastStatusUpdate(saved, null);
            notifyCustomerStatus(saved);

            if (target == OrderStatus.CANCELLED) {
                // The delivery partner cancelling the job cancels the customer's order — this method
                // has already made that terminal, and nothing can re-deliver against it. The money
                // has to follow the goods: without this the customer paid, the parcel stayed on our
                // shelf, and the order sat CANCELLED with the payment untouched and nobody looking.
                // refundAllowed=true: the partner's own cancellation IS the confirmation.
                selfProvider.getObject().applyCancellationSideEffects(saved, note, true);
            } else if (target == OrderStatus.FAILED && saved.getPaymentTransactionId() != null) {
                // A failed delivery is NOT auto-refunded: the parcel is coming back to us and
                // whether the customer wants their money or another attempt is theirs to say. But
                // it is money held against goods they do not have, and FAILED is terminal, so it
                // cannot be left to be noticed by chance.
                log.error("[ORDER] Order {} FAILED at the delivery partner while paid (transaction {})"
                        + " — needs a human decision on refund vs redelivery",
                        orderId, saved.getPaymentTransactionId());
            }
        });
        return true;
    }

    /**
     * Records a delivery event that arrived for an order we had already cancelled.
     *
     * <p>Deliberately does NOT move the status — CANCELLED is terminal and that guard is right —
     * but the parcel evidently moved anyway, which is goods and money that need a human. Before
     * this, such events were dropped without trace: the order read as cleanly cancelled while the
     * courier delivered it.
     *
     * <p>REQUIRES_NEW because it is invoked from the webhook path, which may carry no transaction,
     * and because this record must commit regardless of anything the caller does next.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPostCancellationMovement(UUID orderId, String quiqupStatus) {
        orderRepo.findById(orderId).ifPresent(o -> {
            o.setQuiqupCancelStatus("REFUSED_TOO_LATE");
            String detail = "Quiqup reported '" + quiqupStatus + "' after we cancelled this order";
            o.setQuiqupCancelError(detail.length() > 1000 ? detail.substring(0, 1000) : detail);
            appendTrackingEvent(o, o.getStatus(),
                    "Delivery partner reported '" + quiqupStatus + "' AFTER cancellation — the parcel was not stopped",
                    null, null, null, SYSTEM_ACTOR_ID, "SYSTEM");
            orderRepo.save(o);
        });
        log.error("[QUIQUP] Order {} is CANCELLED but Quiqup reported '{}' — the parcel was delivered "
                + "or is in transit despite the cancellation. Refund/recovery needs a human.",
                orderId, quiqupStatus);
        alertSuperadmins(orderId, "Cancelled order is still being delivered",
                "Order " + orderId + ": Quiqup reported '" + quiqupStatus + "' after cancellation. "
                + "The parcel was not stopped — decide refund vs recovery.");
    }

    /**
     * Broadcasts a real-time status update to the customer via WebSocket.
     * Topic: /topic/orders/{orderId}/status
     */
    public void broadcastStatusUpdate(Order order, String proofImageUrl) {
        String destination = "/topic/orders/" + order.getId() + "/status";
        String presignedUrl = contaboObjectService.getPresignedCourierUrl(proofImageUrl);
        java.util.Map<String, Object> payload = java.util.Map.of(
                "orderId", order.getId().toString(),
                "status",  order.getStatus().name(),
                "proofImageUrl", presignedUrl != null ? presignedUrl : "",
                "timestamp", Instant.now().toString()
        );
        messagingTemplate.convertAndSend((String) destination, (Object) payload);
        log.debug("[ORDER-WS] Status broadcast orderId={} status={}", order.getId(), order.getStatus());
    }

    // =========================================================================
    // #1 — Notifications, supplier status updates, store-courier assignment
    // =========================================================================

    /** Notify suppliers whose products are in the order, plus all superadmins. */
    private void notifyNewOrder(Order order) {
        try {
            java.util.Map<String, String> data = java.util.Map.of(
                    "orderId", order.getId().toString(), "type", "NEW_ORDER");
            // Whoever packs a cash order needs to know the money has not arrived, because collecting it
            // is part of fulfilling it. A neutral "you have a new order" reads as prepaid, which is what
            // every other order is. Suppliers and superadmins keep their own wording — a superadmin does
            // not fulfil anything — so only the cash clause is shared.
            boolean cash = order.isCashOnDelivery() && !order.isMoneyCollected();
            String cashClause = cash
                    ? " Cash on delivery: collect "
                      + formatMoney(order.getTotalAmount(), order.getCurrency()) + " from the customer."
                    : "";
            String supplierBody = "You have a new order to fulfil." + cashClause;
            String adminBody = "A new order has been placed." + cashClause;
            order.getItems().stream()
                    .map(OrderItem::getSupplierId)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .forEach(supplierId -> supplierRepository.findById(supplierId).ifPresent(sup -> {
                        if (sup.getUserId() != null) {
                            pushService.sendToUser(sup.getUserId(), "New order received", supplierBody,
                                    "NEW_ORDER", data);
                        }
                    }));
            userRoleRepository.findUserIdsByRoleName("SUPERADMIN").forEach(uid ->
                    pushService.sendToUser(uid, "New order placed", adminBody, "NEW_ORDER", data));
        } catch (Exception e) {
            log.warn("[ORDER] Failed to send new-order notifications for {}: {}", order.getId(), e.getMessage());
        }
    }

    /** Notify the customer that their order's status changed (in-app feed + push + email). */
    /**
     * Runs a side-effect only AFTER the current transaction commits — so customer
     * notifications (email/push) and WebSocket broadcasts never fire for a status
     * change that later rolls back. Previously these ran inline BEFORE commit: the
     * email lookup ({@link #customerEmail}) issues a JPA query that force-flushes the
     * pending status UPDATE + tracking INSERT mid-transaction, so a constraint failure
     * at flush/commit rolled the status back while the customer had already been
     * emailed/pushed and the admin saw a bare 409. Deferring keeps the persistence
     * step clean and makes the notification exactly mirror the committed state. Falls
     * back to immediate execution when no transaction is active (e.g. called from a
     * non-transactional context).
     */
    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        action.run();
                    } catch (Exception e) {
                        log.warn("[ORDER] after-commit side-effect failed: {}", e.getMessage());
                    }
                }
            });
        } else {
            action.run();
        }
    }

    private void notifyCustomerStatus(Order order) {
        try {
            if (order.getUserId() == null) return;
            String title = "Order update";
            String body;
            if (order.getStatus() == OrderStatus.READY_FOR_PICKUP) {
                title = "Ready for pickup";
                body = (order.getPickupStoreName() != null && !order.getPickupStoreName().isBlank())
                        ? "Your order is ready to collect at " + order.getPickupStoreName() + "."
                        : "Your order is packed and ready to collect at the store.";
            } else {
                body = "Your order is now " + order.getStatus().name().replace('_', ' ').toLowerCase() + ".";
            }
            pushService.sendToUser(order.getUserId(), title, body,
                    "ORDER_STATUS",
                    java.util.Map.of("orderId", order.getId().toString(), "type", "ORDER_STATUS"));
        } catch (Exception e) {
            log.warn("[ORDER] Failed to notify customer of status for {}: {}", order.getId(), e.getMessage());
        }
        // Per-status fulfilment email — no-ops for statuses without a customer milestone
        // (PAID is emailed as the order confirmation; CANCELLED via the cancellation flow).
        sendStatusEmailFor(order);
    }

    /**
     * What a supplier may move an order to: fulfilment and nothing else. Not PAID, which is a statement
     * about money, and not the legacy statuses, which no new order uses.
     */
    private static final Set<OrderStatus> SUPPLIER_STATUSES = Set.of(
            OrderStatus.PACKAGING, OrderStatus.READY_FOR_PICKUP, OrderStatus.IN_COURIER,
            OrderStatus.IN_TRANSIT, OrderStatus.DELIVERED);

    /**
     * Supplier advances the status of an order that is entirely theirs. Suppliers own fulfilment for
     * their items but cannot cancel/fail orders or say an order has been paid for. Same transition
     * rules as the admin flow (PACKAGING → IN_COURIER → IN_TRANSIT → DELIVERED), and those rules are
     * what limit this to paid or cash orders: an unpaid card order can only go to PAID or CANCELLED,
     * and both are refused here.
     *
     * <p>An order has one status, so moving it speaks for every line on it. One line of theirs used to
     * be enough, and one cheap supplier line in a basket could walk platform stock out of the door. A
     * basket with anyone else's lines is moved by staff until each supplier has a status of their own.
     * Answered with a message rather than a 403, because the 403 hides why, and the portal shows this.
     */
    @Transactional
    public OrderResponse supplierUpdateStatus(UUID orderId, UUID supplierUserId,
                                              OrderStatus newStatus, String notes) {
        com.buyology.ecommerce.supplier.domain.Supplier supplier =
                supplierRepository.findByUserId(supplierUserId).orElse(null);
        if (supplier == null) {
            throw new org.springframework.security.access.AccessDeniedException("Supplier account not found");
        }
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        boolean owns = order.getItems().stream()
                .anyMatch(i -> supplier.getId().equals(i.getSupplierId()));
        if (!owns) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "This order does not contain your products");
        }
        if (newStatus == OrderStatus.CANCELLED || newStatus == OrderStatus.FAILED) {
            throw new IllegalArgumentException("Suppliers cannot cancel or fail orders");
        }
        if (!SUPPLIER_STATUSES.contains(newStatus)) {
            throw new IllegalArgumentException("Suppliers can only move an order through packing and delivery");
        }
        boolean wholeOrder = order.getItems().stream()
                .allMatch(i -> supplier.getId().equals(i.getSupplierId()));
        if (!wholeOrder) {
            throw new IllegalStateException(
                    "This order also contains items from other sellers, so our team updates its status.");
        }
        validateTransition(order, newStatus);
        transitionTo(order, newStatus);
        appendTrackingEvent(order, newStatus, notes, null, null, null, supplier.getId(), "SUPPLIER");
        Order saved = orderRepo.save(order);
        runAfterCommit(() -> {
            broadcastStatusUpdate(saved, null);
            notifyCustomerStatus(saved);
        });
        return toOrderResponse(saved);
    }

    /**
     * A distributor moves a retail order of its region store through fulfilment, from the distributor
     * dashboard. The same rules as {@link #supplierUpdateStatus}: packing and delivery only (never PAID,
     * CANCELLED or FAILED, which are money or exceptions and stay with Dithari staff), the order must be
     * entirely that store's, and the transition rules are the storefront's own, so an unpaid card order cannot
     * move at all while a cash order can be packed before it is paid. The customer gets the same status email
     * and push as when Dithari moves it.
     *
     * @param carrier      the courier's name, kept on the order (null leaves it as it is)
     * @param trackingCode the courier's tracking number (null leaves it as it is)
     * @throws OrderNotFoundException when the order has no line of this store
     * @throws IllegalArgumentException for a status outside fulfilment
     * @throws IllegalStateException for another store's lines in the order, or a transition the rules refuse
     */
    @Transactional
    public OrderResponse storeFulfilmentUpdate(UUID orderId, UUID storeId, UUID actorId, OrderStatus newStatus,
                                               String carrier, String trackingCode, String notes) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        if (storeId == null || order.getItems().stream().noneMatch(i -> storeId.equals(i.getStoreId()))) {
            throw new OrderNotFoundException(orderId);
        }
        if (newStatus == null || !SUPPLIER_STATUSES.contains(newStatus)) {
            throw new IllegalArgumentException("A store can only move an order through packing and delivery");
        }
        if (!order.getItems().stream().allMatch(i -> storeId.equals(i.getStoreId()))) {
            throw new IllegalStateException(
                    "This order also contains items from other stores, so our team updates its status.");
        }
        validateTransition(order, newStatus);
        if (carrier != null) order.setCarrierName(carrier);
        if (trackingCode != null) order.setTrackingCode(trackingCode);
        transitionTo(order, newStatus);
        appendTrackingEvent(order, newStatus, notes, null, null, null, actorId, "DISTRIBUTOR");
        Order saved = orderRepo.save(order);
        runAfterCommit(() -> {
            broadcastStatusUpdate(saved, null);
            notifyCustomerStatus(saved);
        });
        return toOrderResponse(saved);
    }

    /** Whether the fulfilment rules allow moving this order to {@code next} now (for read-only views). */
    public boolean allowsTransition(Order order, OrderStatus next) {
        try {
            validateTransition(order, next);
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /**
     * Assigns one of the order's store's courier profiles to the order, stamping the
     * existing courier_* columns. Validates the courier belongs to the order's store.
     */
    @Transactional
    public OrderResponse assignStoreCourier(UUID orderId, UUID adminId, UUID courierProfileId) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        com.buyology.ecommerce.courier.profile.domain.CourierProfile cp =
                courierProfileRepository.findById(courierProfileId)
                        .orElseThrow(() -> new IllegalArgumentException("Courier not found"));
        UUID orderStoreId = (order.getItems() == null || order.getItems().isEmpty())
                ? null : order.getItems().get(0).getStoreId();
        if (orderStoreId != null && cp.getStoreId() != null && !cp.getStoreId().equals(orderStoreId)) {
            throw new IllegalArgumentException("Courier does not belong to this order's store");
        }
        String courierBefore = order.getCourierName();
        order.setCourierUserId(cp.getId());
        order.setCourierName((safe(cp.getFirstName()) + " " + safe(cp.getLastName())).trim());
        order.setCourierPhone(cp.getPhone());
        appendTrackingEvent(order, order.getStatus(),
                "Courier assigned: " + order.getCourierName(), null, null, null, adminId, "ADMIN");
        Order saved = orderRepo.save(order);
        recordActivity(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_COURIER_ASSIGN, orderId, saved,
                com.buyology.ecommerce.activity.service.ActivityChanges.of().change("courier", courierBefore, saved.getCourierName()),
                null);
        broadcastStatusUpdate(saved, null);
        notifyCustomerStatus(saved);
        return toOrderResponse(saved);
    }

    private static String safe(String s) { return s == null ? "" : s; }

    /**
     * Returns the {@code userId} of the customer who placed the given order,
     * used by the event consumer to target push notifications.
     */
    public java.util.Optional<UUID> findUserIdByOrderId(UUID orderId) {
        return orderRepo.findById(orderId).map(Order::getUserId);
    }

    /**
     * Safety net for dropped/lost payment webhooks. An order can be left in
     * PENDING_PAYMENT if the success path never ran (e.g. the app crashed between the
     * payment transaction committing as SUCCESS and the order transition, or the
     * AFTER_COMMIT event was lost). This job finds such orders whose transaction is
     * actually SUCCESS and completes them. It is PROMOTE-ONLY — it never cancels or
     * fails an order — so it can never void or mis-handle a real payment. Runs every 5 min.
     *
     * <p>Cluster-safety, stated once because three fixes now meet here: this job runs on BOTH
     * replicas (no ShedLock). Each order is locked and re-read before promotion, so the full
     * paid-order path (including promo usage and OrderPaidEvent) runs once. The worklist selects
     * only orders with confirmed local payments; abandoned checkouts cannot fill the batch.
     */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${order.reconciliation-interval-ms:300000}")
    @Transactional
    public void reconcileStuckPayments() {
        Instant cutoff = Instant.now().minus(java.time.Duration.ofMinutes(15));
        List<Order> stuck = orderRepo.findPendingWithSuccessfulPayment(cutoff, PageRequest.of(0, 200));
        if (stuck.isEmpty()) return;
        int promoted = 0;
        for (Order order : stuck) {
            lockCartOf(order);
            entityManager.refresh(order, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
            if (order.getStatus() != OrderStatus.PENDING_PAYMENT) continue;
            // Only act on orders that have had time to receive their webhook.
            if (order.getCreatedAt() != null && order.getCreatedAt().isAfter(cutoff)) continue;

            PaymentTransaction tx = paymentTransactionRepo
                    .findFirstByAppOrderIdAndStatusIn(order.getId(),
                            List.of(com.buyology.ecommerce.payment.enums.PaymentStatus.SUCCESS))
                    .orElse(null);
            if (tx == null) continue;                       // no successful payment — leave as-is
            // An order already in the payment-review queue is a human's problem, not this job's.
            if (paymentAnomalyRepo.existsByAppOrderIdAndResolutionNot(order.getId(), "RESOLVED")) continue;
            if (!isPaidAmountSufficient(order, tx)) {
                // Recording is what makes "leave for manual review" true rather than aspirational.
                paymentAnomalyService.recordAndAlert(
                        com.buyology.ecommerce.payment.enums.PaymentAnomalyKind.UNDERPAID,
                        tx, order.getId(), order.getStatus(),
                        "reconciler: paid " + tx.getAmount() + " " + tx.getCurrency()
                                + " against an order total of " + order.getTotalAmount() + " "
                                + order.getCurrency(), "RECONCILER");
                continue;
            }

            applySettledPayment(order, tx, new PaymentSucceededEvent(order.getId(), tx.getId()));
            promoted++;
        }
        if (promoted > 0) {
            log.warn("[RECONCILE] Promoted {} stuck PENDING_PAYMENT order(s) to PAID via webhook recovery", promoted);
        }
    }

    // =========================================================================
    // Trash (superadmin)
    // =========================================================================

    /** How long a deleted order can still be recovered. */
    private static final java.time.Duration TRASH_RETENTION = java.time.Duration.ofDays(30);

    /**
     * Move an order to the trash.
     *
     * <p>Not a DELETE: an order is the record of a real transaction, and a mis-click that
     * vaporises one is unrecoverable. It vanishes from every list immediately (the entity's
     * SQLRestriction sees to that, including the customer's own order history and the revenue
     * report) and is destroyed for good after {@link #TRASH_RETENTION} unless restored.
     */
    @Transactional
    public void trashOrder(UUID orderId, UUID adminUserId) {
        if (!orderRepo.existsIncludingTrash(orderId)) {
            throw new NoSuchElementException("Order not found: " + orderId);
        }
        // Read before it goes: once in the trash the entity's SQLRestriction hides it.
        UUID storeBefore = activityStoreDetached(orderId);
        if (orderRepo.softDelete(orderId, adminUserId, Instant.now()) == 0) {
            throw new IllegalStateException("This order is already in the trash.");
        }
        log.warn("[ORDER-TRASH] Order {} moved to trash by {}", orderId, adminUserId);
        recordActivity(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_TRASH, orderId, storeBefore, null, null);
    }

    /** Bring an order back out of the trash. */
    @Transactional
    public void restoreOrder(UUID orderId) {
        if (orderRepo.restoreDeleted(orderId) == 0) {
            throw new NoSuchElementException("That order is not in the trash.");
        }
        log.warn("[ORDER-TRASH] Order {} restored", orderId);
        recordActivity(com.buyology.ecommerce.activity.service.ActivityActions.ORDER_RESTORE, orderId, activityStoreDetached(orderId), null, null);
    }

    /** The trash, newest first. */
    @Transactional(readOnly = true)
    public TrashPage listTrash(int page, int size) {
        int limit = Math.min(Math.max(1, size), 100);
        int offset = Math.max(0, page) * limit;
        List<TrashedOrder> rows = orderRepo.findTrashed(limit, offset).stream()
                .map(r -> {
                    Instant deletedAt = toInstant(r[1]);
                    return new TrashedOrder(
                            (UUID) r[0],
                            deletedAt,
                            (UUID) r[2],
                            r[3] == null ? null : r[3].toString(),
                            (BigDecimal) r[4],
                            r[5] == null ? null : r[5].toString(),
                            toInstant(r[6]),
                            deletedAt == null ? null : deletedAt.plus(TRASH_RETENTION));
                })
                .toList();
        return new TrashPage(rows, orderRepo.countTrashed(), page, limit);
    }

    /** One trashed order as the trash view shows it, including when it will be destroyed. */
    public record TrashedOrder(UUID id, Instant deletedAt, UUID deletedBy, String status,
                               BigDecimal totalAmount, String currency, Instant createdAt,
                               Instant purgeAt) {}

    public record TrashPage(List<TrashedOrder> content, long totalElements, int page, int size) {}

    /**
     * A timestamptz out of a native query, whichever shape the driver hands back. Casting to one
     * of Timestamp / OffsetDateTime is a coin-flip across driver and Hibernate versions, and the
     * wrong guess is a ClassCastException at runtime rather than a compile error.
     */
    private static Instant toInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant i) return i;
        if (value instanceof java.sql.Timestamp ts) return ts.toInstant();
        if (value instanceof java.time.OffsetDateTime odt) return odt.toInstant();
        if (value instanceof java.time.LocalDateTime ldt) return ldt.toInstant(java.time.ZoneOffset.UTC);
        return null;
    }

    /**
     * Destroy trashed orders whose 30 days are up, with their items and tracking history.
     *
     * <p>Orders with a SETTLED payment are deliberately left in the trash instead. Destroying the
     * record of an order somebody actually paid for is not a decision a background job should
     * take on its own: it breaks the trail from a payment to what it bought, and it would leave
     * that payment looking orphaned to the anomaly sweep, raising an alarm about a deletion that
     * was intentional. Those stay recoverable until a human decides otherwise.
     */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${order.trash-purge-interval-ms:86400000}")
    @Transactional
    public void purgeExpiredTrash() {
        List<UUID> due = orderRepo.findPurgeableTrash(Instant.now().minus(TRASH_RETENTION), 200);
        if (due.isEmpty()) return;
        // Children first: a native DELETE does not run the JPA cascade.
        orderRepo.purgeTrackingEvents(due);
        orderRepo.purgeItems(due);
        int purged = orderRepo.purgeOrders(due);
        log.warn("[ORDER-TRASH] Permanently deleted {} order(s) whose {} days in the trash expired",
                purged, TRASH_RETENTION.toDays());
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /**
     * Monotonic rank of the delivery-progress statuses a courier backend can report,
     * used to reject backward / out-of-order courier syncs. Statuses outside the
     * courier progression rank -1 so any real courier milestone moves forward from them.
     */
    @SuppressWarnings("deprecation") // legacy courier statuses kept for historical orders
    private static int courierStatusRank(OrderStatus s) {
        return switch (s) {
            case PAID                          -> 0;
            case COURIER_ASSIGNED              -> 1;
            case PICKED_UP, IN_COURIER         -> 2;
            case IN_TRANSIT                    -> 3;
            case DELIVERED                     -> 4;
            default                            -> -1;
        };
    }

    /**
     * Validates that the requested status transition is allowed.
     * Throws IllegalStateException for illegal transitions (→ HTTP 409 via GlobalExceptionHandler).
     */
    /**
     * The form every caller should use: it reads the payment method off the order, so no status
     * change can forget that a cash order is allowed to be fulfilled before it is paid for.
     */
    private void validateTransition(Order order, OrderStatus next) {
        validateTransition(order.getStatus(), next, order.getDeliveryMethod(), order.isCashOnDelivery());
    }

    /**
     * @param cashOnDelivery when true, fulfilment may begin from PENDING_PAYMENT — see the
     *                       PENDING_PAYMENT case below.
     */
    @SuppressWarnings("deprecation") // legacy statuses kept for historical orders
    private void validateTransition(OrderStatus current, OrderStatus next, DeliveryMethod method,
                                    boolean cashOnDelivery) {
        boolean isPickup = method == DeliveryMethod.PICKUP;
        boolean allowed = switch (current) {
            // ── New admin-managed flow ────────────────────────────────────────
            //
            // A cash order may start being packed while still PENDING_PAYMENT, and that is the
            // whole of what cash on delivery changes about this machine. Its money arrives at the
            // END of the journey, so waiting for PAID before packing would mean waiting for a
            // payment that by definition cannot happen until the goods have already been handed
            // over — the order would never move at all.
            //
            // Note what does NOT change: a cash order never passes through PAID. Collection is
            // recorded on the order itself (cod_collected_at), not as a fulfilment status, because
            // fulfilment and payment genuinely run on different clocks here. Order.isMoneyCollected()
            // is what the money decisions ask, and it is the reason a cancelled cash order that was
            // never collected cannot refund anything.
            case PENDING_PAYMENT  -> next == OrderStatus.PAID || next == OrderStatus.CANCELLED
                                       || (cashOnDelivery && next == OrderStatus.PACKAGING);
            case PAID             -> next == OrderStatus.PACKAGING || next == OrderStatus.CANCELLED;
            // Pickup orders branch to READY_FOR_PICKUP; delivery orders go to a courier.
            case PACKAGING        -> isPickup
                                       ? next == OrderStatus.READY_FOR_PICKUP || next == OrderStatus.CANCELLED
                                       : next == OrderStatus.IN_COURIER || next == OrderStatus.CANCELLED;
            case READY_FOR_PICKUP -> next == OrderStatus.DELIVERED || next == OrderStatus.CANCELLED || next == OrderStatus.FAILED;
            case IN_COURIER       -> next == OrderStatus.IN_TRANSIT || next == OrderStatus.CANCELLED || next == OrderStatus.FAILED;
            case IN_TRANSIT       -> next == OrderStatus.DELIVERED || next == OrderStatus.FAILED || next == OrderStatus.CANCELLED;
            // ── Legacy flow (historical orders only) ──────────────────────────
            case PROCESSING       -> next == OrderStatus.SHIPPED || next == OrderStatus.CANCELLED;
            case COURIER_ASSIGNED -> next == OrderStatus.PICKED_UP || next == OrderStatus.CANCELLED;
            case PICKED_UP        -> next == OrderStatus.IN_TRANSIT;
            case SHIPPED          -> next == OrderStatus.IN_TRANSIT;
            default               -> false; // DELIVERED, CANCELLED, FAILED are terminal
        };

        if (!allowed) {
            throw new IllegalStateException(
                    "Invalid status transition: " + current + " → " + next);
        }
    }

    /**
     * The one place an order's status changes.
     *
     * <p>It exists because stock did not use to come back. createOrder decrements a store
     * listing's stock the moment the order is built, and six different places wrote the terminal
     * status that should have returned it — customer cancel, admin cancel, the delivery partner,
     * the courier sync, the payment-failed listener, and createOrder's own cancellation of a stale
     * prior order. Every one of them would have had to remember, and none of them did: three
     * declined cards on a five-unit variant left it at two with nothing sold.
     *
     * <p>So the release is not something a branch calls. It is something a status change does, and
     * a terminal branch added later gets it by writing its status the only way this class allows.
     */
    private void transitionTo(Order order, OrderStatus target) {
        OrderStatus from = order.getStatus();
        applyMilestoneTimestamp(order, target);
        order.setStatus(target);

        if (target == OrderStatus.PACKAGING && from != OrderStatus.PACKAGING) {
            // Here rather than in each caller: three paths reach PACKAGING (admin status, admin
            // tracking, supplier), and a courier that is summoned by one of them only is a parcel
            // that waits on the shelf for the others. Listeners run after commit, so a rolled-back
            // status change never summons anybody.
            eventPublisher.publishEvent(new OrderPackagingEvent(order.getId()));
        }

        if (target == OrderStatus.DELIVERED && from != OrderStatus.DELIVERED) {
            // Warranty cards are issued once the customer has the goods. Here for the same reason
            // as packaging: admin, courier, delivery partner and supplier all deliver, and each
            // gets this by writing the status the only way this class allows.
            eventPublisher.publishEvent(new com.buyology.ecommerce.order.event.OrderDeliveredEvent(order.getId()));
        }

        if (releasesStock(from, target)) {
            if (target == OrderStatus.CANCELLED && courierNotConfirmedStopped(order)) {
                // The one case where "cancelled" does not mean "the goods are ours again": a
                // dispatched order whose Quiqup job is not verifiably stopped. Putting these units
                // back would let the last one sell while a courier hands it to the cancelling
                // customer — an oversell on top of a withheld refund. The retry job releases them
                // (through applyCancellationSideEffects) the moment Quiqup confirms.
                log.error("[STOCK] Order {} cancelled but its Quiqup job {} is not confirmed stopped "
                        + "(status={}). Withholding {} — the units stay reserved until the courier "
                        + "is verifiably stopped.", order.getId(), order.getQuiqupOrderId(),
                        order.getQuiqupCancelStatus(), "the stock release");
            } else {
                // In THIS transaction, deliberately — see StockReservationService.releaseForOrder
                // for why splitting it off would both hang and double-count.
                stockReservationService.releaseForOrder(order);
            }
        } else if (target == OrderStatus.FAILED
                && order.getStockReservedAt() != null && order.getStockRestoredAt() == null) {
            log.error("[STOCK] Order {} failed at {} while still holding reserved stock. The parcel "
                    + "is out of our hands, so the units are NOT returned automatically — restock "
                    + "them when it physically comes back.", order.getId(), from);
        }
    }

    /**
     * True when this order was handed to Quiqup and the job is not verifiably stopped.
     *
     * <p>The evidence bar is the same one the refund uses: CONFIRMED (we checked) or
     * CONFIRMED_BY_PARTNER (they cancelled it themselves). PENDING, UNCONFIRMED, NEEDS_HUMAN,
     * REFUSED_TOO_LATE and null-with-a-job all mean a courier may still be moving.
     */
    private static boolean courierNotConfirmedStopped(Order order) {
        if (order.getQuiqupOrderId() == null || order.getQuiqupOrderId().isBlank()) {
            return false;   // never dispatched — nothing to stop
        }
        String status = order.getQuiqupCancelStatus();
        return !"CONFIRMED".equals(status) && !"CONFIRMED_BY_PARTNER".equals(status);
    }

    /**
     * Which terminal transitions put the units back on the shelf.
     *
     * <p>Cancellation always does: it is only allowed up to IN_COURIER, the business already
     * auto-refunds there, and the goods come back to us. A failed <em>payment</em> does too —
     * nothing ever left. A failed <em>delivery</em> does not: that parcel is with a courier or on
     * its way back, and inventing a sellable unit for it oversells the last one. Whether a human
     * refunds or redelivers is already an open question at that point.
     */
    @SuppressWarnings("deprecation") // PROCESSING kept for historical orders
    static boolean releasesStock(OrderStatus from, OrderStatus to) {
        if (to == OrderStatus.CANCELLED) {
            return true;
        }
        return to == OrderStatus.FAILED
                && (from == OrderStatus.PENDING_PAYMENT || from == OrderStatus.PROCESSING);
    }

    @SuppressWarnings("deprecation") // SHIPPED kept for legacy orders
    private void applyMilestoneTimestamp(Order order, OrderStatus next) {
        Instant now = Instant.now();
        switch (next) {
            case PAID       -> order.setPaidAt(now);
            case IN_COURIER -> order.setShippedAt(now);
            case SHIPPED    -> order.setShippedAt(now);
            case DELIVERED  -> order.setDeliveredAt(now);
            case CANCELLED  -> order.setCancelledAt(now);
            default         -> { /* no milestone for other statuses */ }
        }
    }

    private void appendTrackingEvent(Order order, OrderStatus status, String notes,
                                      Double lat, Double lng, String locationDescription,
                                      UUID actorId, String actorRole) {
        appendTrackingEvent(order, status, notes, lat, lng, locationDescription, null, actorId, actorRole);
    }

    private void appendTrackingEvent(Order order, OrderStatus status, String notes,
                                      Double lat, Double lng, String locationDescription,
                                      String proofImageUrl,
                                      UUID actorId, String actorRole) {
        OrderTrackingEvent event = new OrderTrackingEvent();
        event.setOrder(order);
        event.setStatus(status);
        event.setNotes(notes);
        event.setLatitude(lat);
        event.setLongitude(lng);
        event.setLocationDescription(locationDescription);
        event.setProofImageUrl(proofImageUrl);
        event.setActorId(actorId);
        event.setActorRole(actorRole);
        order.getTrackingHistory().add(event);
    }

    // =========================================================================
    // Mappers
    // =========================================================================

    private OrderResponse toOrderResponse(Order o) {
        OrderResponse res = new OrderResponse();
        res.setId(o.getId());
        res.setUserId(o.getUserId());
        res.setCartId(o.getCartId());
        res.setPaymentTransactionId(o.getPaymentTransactionId());
        res.setCourierUserId(o.getCourierUserId());
        res.setDeliveryOrderId(o.getDeliveryOrderId());
        res.setCourierName(o.getCourierName());
        res.setCourierPhone(o.getCourierPhone());
        res.setDeliveryMethod(o.getDeliveryMethod());
        res.setVatAmount(o.getVatAmount());
        res.setVatRatePercent(o.getVatRatePercent());
        res.setPaymentMethod(o.getPaymentMethod());
        res.setMoneyCollected(o.isMoneyCollected());
        res.setCodCollectedAt(o.getCodCollectedAt());
        res.setCodCollectedAmount(o.getCodCollectedAmount());
        res.setStatus(o.getStatus());
        res.setDeliveryAddressId(o.getDeliveryAddressId());
        res.setRecipientFirstName(o.getRecipientFirstName());
        res.setRecipientLastName(o.getRecipientLastName());
        res.setRecipientPhone(o.getRecipientPhone());
        res.setAddressLine1(o.getAddressLine1());
        res.setAddressLine2(o.getAddressLine2());
        res.setCity(o.getCity());
        res.setState(o.getState());
        res.setCountry(o.getCountry());
        res.setPostalCode(o.getPostalCode());
        res.setDeliveryLatitude(o.getDeliveryLatitude());
        res.setDeliveryLongitude(o.getDeliveryLongitude());
        res.setPickupStoreId(o.getPickupStoreId());
        res.setPickupStoreName(o.getPickupStoreName());
        res.setPickupStoreAddress(o.getPickupStoreAddress());
        res.setSubtotal(o.getSubtotal());
        res.setShippingFee(o.getShippingFee());
        res.setDiscount(o.getDiscount());
        res.setTotalAmount(o.getTotalAmount());
        res.setCurrency(o.getCurrency());
        res.setCreditApplied(o.getCreditApplied());
        res.setCreditCurrency(o.getCreditCurrency());
        res.setCountryCode(o.getCountryCode());
        res.setCouponCode(o.getCouponCode());
        res.setTrackingCode(o.getTrackingCode());
        res.setCarrierName(o.getCarrierName());
        res.setPaidAt(o.getPaidAt());
        res.setShippedAt(o.getShippedAt());
        res.setDeliveredAt(o.getDeliveredAt());
        res.setCancelledAt(o.getCancelledAt());
        res.setCancellationReason(o.getCancellationReason());
        // Parsed into an object here so no client has to JSON.parse a field of a parsed response.
        // Unreadable stored JSON comes back null rather than throwing — an order stays viewable
        // whatever is in this column.
        res.setCancellationFeedback(CancellationFeedbackCodec.fromStoredJson(o.getCancellationFeedback()));
        res.setCreatedAt(o.getCreatedAt());
        res.setUpdatedAt(o.getUpdatedAt());

        // Populate store coordinates from the first item (EXPRESS orders are from one store)
        if (o.getItems() != null && !o.getItems().isEmpty()) {
            UUID storeId = o.getItems().get(0).getStoreId();
            if (storeId != null) {
                storeLocationRepo.findByStoreIdAndIsPrimary(storeId, true).ifPresent(loc -> {
                    res.setStoreLatitude(loc.getLatitude());
                    res.setStoreLongitude(loc.getLongitude());
                });
            }
        }

        // Resolve product display name + primary image per item, batched (one query each) so the
        // order-detail view can show real products, not just SKUs.
        Map<UUID, String> productNames = resolveEnglishProductNames(o.getItems());
        Map<UUID, String> productImages = resolvePrimaryImageUrls(o.getItems());
        // Cards exist only once an order is delivered, so undelivered orders skip the query.
        Map<UUID, List<com.buyology.ecommerce.warranty.dto.OrderItemWarranty>> warranties =
                o.getDeliveredAt() == null ? Map.of() : orderWarrantyReader.forOrder(o.getId());
        res.setItems(o.getItems().stream().map(i -> {
            OrderItemResponse item = toItemResponse(i, productNames, productImages);
            // Null-checked first: an item not yet flushed has no id, and Map.of() rejects a null key.
            item.setWarranties(i.getId() == null ? null : warranties.get(i.getId()));
            return item;
        }).toList());
        res.setTrackingHistory(o.getTrackingHistory().stream().map(this::toTrackingEventResponse).toList());

        // Customer account contact (email/phone) for admin/order-detail views. Looked up once per
        // single-order response — list endpoints use toSummaryResponse, so no N+1 here.
        populateCustomerContact(res, o);
        return res;
    }

    private OrderAdminResponse toAdminOrderResponse(Order o) {
        OrderResponse base = toOrderResponse(o);
        OrderAdminResponse res = new OrderAdminResponse();

        // Copied by reflection rather than by hand. The hand-written version listed 48 of
        // OrderResponse's 58 properties, and the missing ten were not decisions — nobody chose to
        // withhold the B2B credit applied to an order, or the store's map pin, from the admin
        // looking at that order. They were simply added to the response later and never added
        // here, which is the failure mode a 60-line copy has by construction: it is correct only
        // until the next field, and nothing fails when it stops being.
        //
        // OrderAdminResponse extends OrderResponse, so every property matches by name and type and
        // the copy is total. The admin-only fields below are set afterwards, as they always were.
        org.springframework.beans.BeanUtils.copyProperties(base, res);

        // Set additional admin-only fields
        if (o.getItems() != null && !o.getItems().isEmpty()) {
            res.setStoreId(o.getItems().get(0).getStoreId());
        }

        // Dispatch state is admin-only: whether the order reached Quiqup, and why it did not.
        res.setQuiqupOrderId(o.getQuiqupOrderId());
        res.setQuiqupStatus(o.getQuiqupStatus());
        res.setQuiqupDispatchedAt(o.getQuiqupDispatchedAt());
        res.setQuiqupDispatchError(o.getQuiqupDispatchError());
        res.setQuiqupReleasedAt(o.getQuiqupReleasedAt());
        // The cancel leg, so an admin can see WHY a cancelled order's refund is being held and
        // recover it — before this, the only cancel control needed a Quiqup job id shown nowhere.
        res.setQuiqupCancelStatus(o.getQuiqupCancelStatus());
        res.setQuiqupCancelConfirmedAt(o.getQuiqupCancelConfirmedAt());
        res.setQuiqupCancelError(o.getQuiqupCancelError());
        res.setCancelRefundInitiatedAt(o.getCancelRefundInitiatedAt());
        return res;
    }

    private OrderItemResponse toItemResponse(OrderItem i, Map<UUID, String> productNames,
                                             Map<UUID, String> productImages) {
        OrderItemResponse res = new OrderItemResponse();
        res.setId(i.getId());
        res.setProductId(i.getProductId());
        res.setVariantId(i.getVariantId());
        res.setStoreId(i.getStoreId());
        if (i.getProductId() != null) {
            res.setProductName(productNames.get(i.getProductId()));
            res.setProductImage(productImages.get(i.getProductId()));
        }
        // Fall back to the SKU when the product has no translated title, so the row is never nameless.
        if (res.getProductName() == null || res.getProductName().isBlank()) {
            res.setProductName(i.getVariantSku() != null && !i.getVariantSku().isBlank()
                    ? i.getVariantSku() : i.getProductSku());
        }
        res.setProductSku(i.getProductSku());
        res.setVariantSku(i.getVariantSku());
        res.setQuantity(i.getQuantity());
        res.setUnitPrice(i.getUnitPrice());
        res.setOriginalUnitPrice(i.getOriginalUnitPrice());
        res.setTotalPrice(i.getTotalPrice());
        res.setCreatedAt(i.getCreatedAt());
        return res;
    }

    private TrackingEventResponse toTrackingEventResponse(OrderTrackingEvent e) {
        TrackingEventResponse res = new TrackingEventResponse();
        res.setId(e.getId());
        res.setStatus(e.getStatus());
        res.setNotes(e.getNotes());
        res.setLatitude(e.getLatitude());
        res.setLongitude(e.getLongitude());
        res.setLocationDescription(e.getLocationDescription());
        res.setProofImageUrl(contaboObjectService.getPresignedCourierUrl(e.getProofImageUrl()));
        res.setActorId(e.getActorId());
        res.setActorRole(e.getActorRole());
        res.setCreatedAt(e.getCreatedAt());
        return res;
    }

    private OrderSummaryResponse toSummaryResponse(Order o) {
        OrderSummaryResponse res = new OrderSummaryResponse();
        res.setId(o.getId());
        res.setUserId(o.getUserId());
        if (o.getItems() != null && !o.getItems().isEmpty()) {
            res.setStoreId(o.getItems().get(0).getStoreId());
        }
        res.setDeliveryMethod(o.getDeliveryMethod());
        // The order list is where an admin spots cash orders still owing money, so the summary
        // carries both facts — the method, and whether the cash has actually been banked.
        res.setPaymentMethod(o.getPaymentMethod());
        res.setMoneyCollected(o.isMoneyCollected());
        res.setStatus(o.getStatus());
        res.setTotalAmount(o.getTotalAmount());
        res.setCurrency(o.getCurrency());
        res.setCountryCode(o.getCountryCode());
        res.setTrackingCode(o.getTrackingCode());
        res.setCarrierName(o.getCarrierName());
        res.setRecipientFirstName(o.getRecipientFirstName());
        res.setRecipientLastName(o.getRecipientLastName());
        res.setCity(o.getCity());
        res.setCountry(o.getCountry());
        res.setPaidAt(o.getPaidAt());
        res.setDeliveredAt(o.getDeliveredAt());
        res.setCreatedAt(o.getCreatedAt());
        res.setUpdatedAt(o.getUpdatedAt());
        return res;
    }

    private boolean isSameCountry(String code1, String code2) {
        return com.buyology.ecommerce.common.utils.CountryCodeUtil.isSameCountry(code1, code2);
    }
}
