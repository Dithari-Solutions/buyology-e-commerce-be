package com.buyology.ecommerce.promo.service;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.OpenCartLine;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.notification.service.PushNotificationService;
import com.buyology.ecommerce.promo.domain.DiscountType;
import com.buyology.ecommerce.promo.domain.PromoCode;
import com.buyology.ecommerce.promo.domain.PromoCodeUsage;
import com.buyology.ecommerce.promo.domain.TokenRedemptionConfig;
import com.buyology.ecommerce.promo.dto.*;
import com.buyology.ecommerce.promo.repository.PromoCodeRepository;
import com.buyology.ecommerce.promo.repository.PromoCodeUsageRepository;
import com.buyology.ecommerce.promo.repository.TokenRedemptionConfigRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PromoCodeService {

    private static final Logger log = LoggerFactory.getLogger(PromoCodeService.class);

    private static final SecureRandom RNG = new SecureRandom();
    // Excludes ambiguous characters (0/O, 1/I) so codes are easy to read/type.
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

    private final PromoCodeRepository promoCodeRepo;
    private final PromoCodeUsageRepository usageRepo;
    private final UserRepository userRepo;
    private final AuthCredentialRepository authCredentialRepo;
    private final PushNotificationService pushService;
    private final EmailService emailService;
    private final ObjectMapper objectMapper;
    private final TokenRedemptionConfigRepository tokenConfigRepo;
    private final UserProfilesRepository userProfilesRepo;
    private final ProductRepository productRepository;
    private final CartItemRepository cartItemRepository;
    private final CurrencyExchangeService currencyExchangeService;
    /**
     * The currency a code's FIXED value and minimum are written in, or blank when nobody has said.
     * See {@code promo.amount-currency} in application-prod.properties for why blank is the default.
     */
    private final String amountCurrency;

    /** One basket line, as a promo code needs to see it. */
    public record PromoLine(UUID productId, BigDecimal lineTotal) {
    }

    public PromoCodeService(PromoCodeRepository promoCodeRepo,
                            PromoCodeUsageRepository usageRepo,
                            UserRepository userRepo,
                            AuthCredentialRepository authCredentialRepo,
                            PushNotificationService pushService,
                            EmailService emailService,
                            ObjectMapper objectMapper,
                            TokenRedemptionConfigRepository tokenConfigRepo,
                            UserProfilesRepository userProfilesRepo,
                            ProductRepository productRepository,
                            CartItemRepository cartItemRepository,
                            CurrencyExchangeService currencyExchangeService,
                            @Value("${promo.amount-currency:}") String amountCurrency) {
        this.promoCodeRepo = promoCodeRepo;
        this.usageRepo = usageRepo;
        this.userRepo = userRepo;
        this.authCredentialRepo = authCredentialRepo;
        this.pushService = pushService;
        this.emailService = emailService;
        this.objectMapper = objectMapper;
        this.tokenConfigRepo = tokenConfigRepo;
        this.userProfilesRepo = userProfilesRepo;
        this.productRepository = productRepository;
        this.cartItemRepository = cartItemRepository;
        this.currencyExchangeService = currencyExchangeService;
        this.amountCurrency = amountCurrency == null ? "" : amountCurrency.trim().toUpperCase(Locale.ROOT);
    }

    // ── Customer: validate promo code ────────────────────────────────────────

    /**
     * The preview a checkout shows before the order exists.
     *
     * <p>All a client sends is a total and some product ids, and an installed app cannot be made to
     * send more, so the rest is read from the shopper's own open cart. It has to come to the figure
     * {@link #validateForOrder} will: a preview that promises more than the order grants is a customer
     * charged more than the screen said.
     */
    public ValidatePromoCodeResponse validateAndCalculate(String code, UUID userId,
                                                         BigDecimal orderAmount,
                                                         List<UUID> productIds) {
        return evaluate(code, userId, orderAmount, new PreviewBasket(userId, orderAmount, productIds));
    }

    /** The same rules on the real thing: the order's own lines, in the order's own currency. */
    public ValidatePromoCodeResponse validateForOrder(String code, UUID userId, BigDecimal subtotal,
                                                      String currency, List<PromoLine> lines) {
        return evaluate(code, userId, subtotal, new OrderBasket(currency, lines));
    }

    /** What a code is judged against. An order knows all of this; a preview has to work it out. */
    private interface Basket {
        String currency();

        List<UUID> productIds();

        /** What the lines of these products add up to. */
        BigDecimal amountOf(Set<UUID> products);
    }

    private record OrderBasket(String currency, List<PromoLine> lines) implements Basket {

        @Override
        public List<UUID> productIds() {
            return lines.stream().map(PromoLine::productId).distinct().toList();
        }

        @Override
        public BigDecimal amountOf(Set<UUID> products) {
            return lines.stream()
                    .filter(line -> products.contains(line.productId()))
                    .map(PromoLine::lineTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    /** Reads the cart only when a code actually needs it, so a plain 10% code costs no query. */
    private final class PreviewBasket implements Basket {

        private final UUID userId;
        private final BigDecimal orderAmount;
        private final List<UUID> requested;
        private List<OpenCartLine> cartLines;

        PreviewBasket(UUID userId, BigDecimal orderAmount, List<UUID> requested) {
            this.userId = userId;
            this.orderAmount = orderAmount;
            this.requested = requested;
        }

        /** Rows arrive newest cart first; only that cart is this basket. */
        private List<OpenCartLine> cartLines() {
            if (cartLines == null) {
                List<OpenCartLine> rows = cartItemRepository.findOpenCartLinesByUserId(userId);
                UUID newest = rows.isEmpty() ? null : rows.get(0).cartId();
                cartLines = rows.stream().filter(row -> row.cartId().equals(newest)).toList();
            }
            return cartLines;
        }

        @Override
        public String currency() {
            return cartLines().stream()
                    .map(OpenCartLine::currency)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .or(() -> userProfilesRepo.findByUserId(userId).map(UserProfiles::getPreferredCurrency))
                    .orElse(amountCurrency);
        }

        @Override
        public List<UUID> productIds() {
            return requested != null && !requested.isEmpty()
                    ? requested
                    : cartLines().stream().map(OpenCartLine::productId).distinct().toList();
        }

        /**
         * When everything asked about is eligible the client's total is the answer, and that is the
         * only way to answer for Buy Now, whose one product is not in any cart. Only a mixed basket
         * needs the split, and a mixed basket is always a real cart.
         */
        @Override
        public BigDecimal amountOf(Set<UUID> products) {
            if (products.containsAll(productIds())) {
                return orderAmount;
            }
            return cartLines().stream()
                    .filter(line -> products.contains(line.productId()))
                    .map(OpenCartLine::lineTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .min(orderAmount);
        }
    }

    private ValidatePromoCodeResponse evaluate(String code, UUID userId, BigDecimal orderAmount, Basket basket) {
        Optional<PromoCode> opt = promoCodeRepo.findByCodeIgnoreCaseAndIsActiveTrue(code);
        if (opt.isEmpty()) {
            return ValidatePromoCodeResponse.invalid("Promo code not found or inactive");
        }
        PromoCode pc = opt.get();

        // Personal codes (token-redeemed or admin-issued) belong to one user only.
        if (pc.getTargetUserId() != null && !pc.getTargetUserId().equals(userId)) {
            return ValidatePromoCodeResponse.invalid("This promo code is not valid for your account");
        }

        if (pc.getExpiresAt() != null && pc.getExpiresAt().isBefore(Instant.now())) {
            return ValidatePromoCodeResponse.invalid("Promo code has expired");
        }

        // Per-user signup window (e.g. WELCOME10 is valid for 7 days after the customer signs up).
        if (pc.getValidDaysFromSignup() != null) {
            Users user = userRepo.findById(userId).orElse(null);
            if (user == null || user.getCreatedAt() == null) {
                return ValidatePromoCodeResponse.invalid("This promo code is not valid for your account");
            }
            Instant windowEnd = user.getCreatedAt().plus(pc.getValidDaysFromSignup(), ChronoUnit.DAYS);
            if (Instant.now().isAfter(windowEnd)) {
                return ValidatePromoCodeResponse.invalid(
                        "This welcome offer is only valid for " + pc.getValidDaysFromSignup() + " days after signup");
            }
        }

        BigDecimal minimum;
        BigDecimal fixedValue;
        try {
            minimum = inOrderCurrency(pc.getMinimumOrderAmount(), basket);
            fixedValue = pc.getDiscountType() == DiscountType.PERCENTAGE
                    ? null : inOrderCurrency(pc.getDiscountValue(), basket);
        } catch (IllegalStateException noRate) {
            // No usable rate. Guessing is how a code ends up worth the wrong amount, and the customer
            // loses nothing that a retry will not give back.
            log.warn("[PROMO] Code {} could not be converted for this basket: {}", pc.getCode(), noRate.getMessage());
            return ValidatePromoCodeResponse.invalid("This promo code can't be applied right now. Please try again shortly.");
        }

        if (minimum != null && orderAmount.compareTo(minimum) < 0) {
            boolean converted = pc.getMinimumOrderAmount().compareTo(minimum) != 0;
            return ValidatePromoCodeResponse.invalid("Minimum order amount of " + minimum
                    + (converted ? " " + basket.currency() : "") + " required");
        }

        boolean atTotalLimit = pc.getMaxUsesTotal() != null
                && usageRepo.countByPromoCode(pc) >= pc.getMaxUsesTotal();
        boolean atCustomerLimit = pc.getMaxUsesPerCustomer() != null
                && usageRepo.countByPromoCodeAndUserId(pc, userId) >= pc.getMaxUsesPerCustomer();

        if (atTotalLimit || atCustomerLimit) {
            // Those counts include codes being held by orders that have been placed but not paid
            // for, which is what stops one code being spent on several orders at once. It also means
            // a customer can be blocked by their own unfinished checkout — telling them the code is
            // "used up" would send them to support over an order they can cancel themselves.
            if (usageRepo.existsByPromoCode_IdAndUserIdAndStatus(
                    pc.getId(), userId, PromoCodeUsage.Status.RESERVED)) {
                return ValidatePromoCodeResponse.invalid(
                        "This code is already applied to an order you haven't paid for yet. "
                        + "Complete or cancel that order to use it here.");
            }
            return ValidatePromoCodeResponse.invalid(atTotalLimit
                    ? "Promo code has reached its maximum usage limit"
                    : "You have already used this promo code the maximum number of times");
        }

        // Which lines the code covers. A line has to pass every restriction the code states: each
        // field is documented as "null means all", which makes each one a further limit, not an
        // alternative.
        List<UUID> allowedProducts = parseUuidList(pc.getApplicableProductIds());
        List<UUID> allowedCategories = parseUuidList(pc.getApplicableCategoryIds());
        boolean restricted = !allowedProducts.isEmpty() || !allowedCategories.isEmpty();
        Set<UUID> eligible = null;
        if (restricted) {
            eligible = new HashSet<>(basket.productIds());
            if (!allowedProducts.isEmpty()) {
                eligible.retainAll(allowedProducts);
            }
            if (!allowedCategories.isEmpty() && !eligible.isEmpty()) {
                eligible.retainAll(productsInCategories(List.copyOf(eligible), allowedCategories));
            }
            if (eligible.isEmpty()) {
                return ValidatePromoCodeResponse.invalid("Promo code is not applicable to the selected products");
            }
        }

        // Excluded categories (e.g. WELCOME10 cannot be used on laptops): reject the whole
        // order if any item belongs to, or sits under, an excluded category.
        List<UUID> excludedCategories = parseUuidList(pc.getExcludedCategoryIds());
        if (!excludedCategories.isEmpty() && !basket.productIds().isEmpty()
                && !productsInCategories(basket.productIds(), excludedCategories).isEmpty()) {
            return ValidatePromoCodeResponse.invalid(
                    "This promo code can't be used on some items in your order (e.g. laptops)");
        }

        // The discount runs on the lines the code covers and nothing else. It used to run on the whole
        // subtotal once one line matched, so 50% off a 20 AED accessory took 50% off the laptop beside
        // it. The minimum above stays on the whole basket: it is about the size of the order.
        BigDecimal covered = restricted ? basket.amountOf(eligible) : orderAmount;
        if (covered.signum() <= 0) {
            return ValidatePromoCodeResponse.invalid("Promo code is not applicable to the selected products");
        }
        BigDecimal discount = calculateDiscount(pc, covered, fixedValue);
        return ValidatePromoCodeResponse.valid(pc.getId(), discount, pc.getDiscountType(), pc.getDiscountValue());
    }

    /** The products that sit in, or anywhere under, one of these categories. */
    private Set<UUID> productsInCategories(List<UUID> productIds, List<UUID> categories) {
        Set<UUID> matching = new HashSet<>();
        for (Object[] lineage : productRepository.findCategoryLineageByProductIds(productIds)) {
            for (int level = 1; level < lineage.length; level++) {
                if (lineage[level] != null && categories.contains(lineage[level])) {
                    matching.add((UUID) lineage[0]);
                    break;
                }
            }
        }
        return matching;
    }

    /**
     * A code's amount in the basket's currency, or the amount as written when no currency has been
     * declared for codes. The two only differ once {@code promo.amount-currency} is set.
     */
    private BigDecimal inOrderCurrency(BigDecimal amount, Basket basket) {
        if (amount == null || amountCurrency.isEmpty()) {
            return amount;
        }
        String currency = basket.currency();
        return currency == null || amountCurrency.equalsIgnoreCase(currency)
                ? amount
                : currencyExchangeService.convert(amount, amountCurrency, currency);
    }

    /**
     * Claims a code for an order that has just been placed.
     *
     * <p>This is where a code is actually taken out of circulation. Limits used to be checked
     * against redemptions alone, and redemptions were only written once an order was paid — so
     * between placing an order and paying for it a single-use code still looked untouched. Ten
     * orders could each be created carrying the same code, each pass validation, and each keep its
     * discount when paid. The unique constraint did not help: it identifies a redemption by
     * (promo, customer, order), and those were ten different orders.
     *
     * <p>The limits are re-checked here rather than trusted from validation, under a write lock on
     * the promo row. Validation happened earlier and against a count that a concurrent checkout may
     * since have changed; the lock is what makes read-check-insert one step, so two customers
     * racing for the last use of a code cannot both win it.
     *
     * @return true if the code is now held for this order, false if it was already exhausted and
     *         the caller must strip the discount before charging anyone
     */
    @Transactional
    public boolean reserveUsage(UUID promoCodeId, UUID orderId, UUID userId, BigDecimal discountApplied) {
        PromoCode pc = promoCodeRepo.findByIdForUpdate(promoCodeId).orElse(null);
        if (pc == null) {
            log.warn("[PROMO] Order {} references promo {} which no longer exists", orderId, promoCodeId);
            return false;
        }

        // An order that already holds this code (a retried checkout) keeps it — re-reserving is a
        // no-op, not a second claim.
        if (usageRepo.findByPromoCode_IdAndOrderId(promoCodeId, orderId).isPresent()) {
            return true;
        }

        if (pc.getMaxUsesTotal() != null && usageRepo.countByPromoCode(pc) >= pc.getMaxUsesTotal()) {
            log.warn("[PROMO] Code {} exhausted before order {} could claim it", pc.getCode(), orderId);
            return false;
        }
        if (pc.getMaxUsesPerCustomer() != null
                && usageRepo.countByPromoCodeAndUserId(pc, userId) >= pc.getMaxUsesPerCustomer()) {
            log.warn("[PROMO] Customer {} has no uses of code {} left for order {}",
                    userId, pc.getCode(), orderId);
            return false;
        }

        PromoCodeUsage usage = new PromoCodeUsage();
        usage.setPromoCode(pc);
        usage.setOrderId(orderId);
        usage.setUserId(userId);
        usage.setDiscountApplied(discountApplied);
        usage.setStatus(PromoCodeUsage.Status.RESERVED);

        // Flushed, not just queued: a constraint violation has to surface here, while the caller can
        // still act on it. Deliberately not caught — the one violation this insert could raise is the
        // duplicate already ruled out above, so reaching it means something unexpected, and
        // swallowing it would leave the enclosing checkout transaction marked rollback-only and fail
        // at commit with an exception that says nothing about promo codes.
        usageRepo.saveAndFlush(usage);
        return true;
    }

    /**
     * Gives a code back when the order holding it dies.
     *
     * <p>Only reservations are released. A redeemed code was actually spent by a customer who got
     * the discount, and handing it back on cancellation would let the discount be taken twice —
     * once in money and once in a fresh use of the code.
     */
    @Transactional
    public void releaseReservation(UUID orderId) {
        releaseReservationInternal(orderId);
    }

    private void releaseReservationInternal(UUID orderId) {
        long released = usageRepo.deleteByOrderIdAndStatus(orderId, PromoCodeUsage.Status.RESERVED);
        if (released > 0) {
            log.info("[PROMO] Released {} promo reservation(s) held by order {}", released, orderId);
        }
    }

    /**
     * Releases a hold in a transaction of its own.
     *
     * <p>For callers that run <em>after</em> the order's fate is already committed — the
     * cancellation side effects, which Spring invokes from an after-commit callback. There the
     * release cannot be atomic with the cancellation (that transaction is finished), and joining
     * the caller would mean a failure here marks its transaction rollback-only and takes the rest
     * of the side effects down with it.
     *
     * <p>{@link #releaseReservation} is the right one everywhere the order's new status is still
     * uncommitted, because there the two genuinely must stand or fall together: an order left
     * payable whose code has been handed back is the double-redemption this whole mechanism exists
     * to prevent.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseReservationIndependently(UUID orderId) {
        releaseReservationInternal(orderId);
    }

    /**
     * Marks the code an order was holding as actually spent, now that the order is paid.
     *
     * <p>Normally this only flips the reservation made at checkout. The insert path is for orders
     * placed before reservations existed, which reach payment with no row to flip and must still
     * record their redemption.
     */
    @Transactional
    public void recordUsage(UUID promoCodeId, UUID orderId, UUID userId, BigDecimal discountApplied) {
        // A missing promo must fail the transaction, not silently no-op while the
        // order keeps the discount.
        PromoCode pc = promoCodeRepo.findById(promoCodeId)
                .orElseThrow(() -> new NoSuchElementException("Promo code not found: " + promoCodeId));

        PromoCodeUsage existing = usageRepo.findByPromoCode_IdAndOrderId(promoCodeId, orderId).orElse(null);
        if (existing != null) {
            if (existing.getStatus() != PromoCodeUsage.Status.REDEEMED) {
                existing.setStatus(PromoCodeUsage.Status.REDEEMED);
                usageRepo.save(existing);
            }
            return;
        }

        PromoCodeUsage usage = new PromoCodeUsage();
        usage.setPromoCode(pc);
        usage.setOrderId(orderId);
        usage.setUserId(userId);
        usage.setDiscountApplied(discountApplied);
        usage.setStatus(PromoCodeUsage.Status.REDEEMED);
        try {
            usageRepo.saveAndFlush(usage);
        } catch (DataIntegrityViolationException e) {
            // Unique constraint (promo_code_id, user_id, order_id) tripped by a
            // concurrent/retried checkout — the redemption was already recorded.
            throw new IllegalStateException("Promo code already used", e);
        }
    }

    // ── Admin: create promo code ─────────────────────────────────────────────

    @Transactional
    public PromoCodeResponse createPromoCode(CreatePromoCodeRequest req) {
        validateDiscount(req.getDiscountType(), req.getDiscountValue());
        if (promoCodeRepo.existsByCodeIgnoreCase(req.getCode())) {
            throw new IllegalArgumentException("Promo code already exists: " + req.getCode());
        }

        PromoCode pc = new PromoCode();
        pc.setCode(req.getCode().toUpperCase());
        pc.setDiscountType(req.getDiscountType());
        pc.setDiscountValue(req.getDiscountValue());
        pc.setMinimumOrderAmount(req.getMinimumOrderAmount());
        pc.setMaxUsesTotal(req.getMaxUsesTotal());
        pc.setMaxUsesPerCustomer(req.getMaxUsesPerCustomer());
        pc.setExpiresAt(req.getExpiresAt());
        pc.setValidDaysFromSignup(req.getValidDaysFromSignup());
        pc.setDescription(req.getDescription());
        pc.setActive(true);

        if (req.getApplicableProductIds() != null && !req.getApplicableProductIds().isEmpty()) {
            pc.setApplicableProductIds(toJson(req.getApplicableProductIds()));
        }
        if (req.getApplicableCategoryIds() != null && !req.getApplicableCategoryIds().isEmpty()) {
            pc.setApplicableCategoryIds(toJson(req.getApplicableCategoryIds()));
        }
        if (req.getExcludedCategoryIds() != null && !req.getExcludedCategoryIds().isEmpty()) {
            pc.setExcludedCategoryIds(toJson(req.getExcludedCategoryIds()));
        }

        return toResponse(promoCodeRepo.save(pc));
    }

    public List<PromoCodeResponse> listAll() {
        return promoCodeRepo.findAll().stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    /** Admin: who redeemed this promo, on which order, for how much (newest first). */
    public List<PromoUsageResponse> listUsages(UUID promoCodeId) {
        return usageRepo.findByPromoCode_IdOrderByUsedAtDesc(promoCodeId).stream()
                .map(u -> {
                    String name = userRepo.findById(u.getUserId())
                            .map(usr -> ((usr.getFirstName() == null ? "" : usr.getFirstName()) + " "
                                    + (usr.getLastName() == null ? "" : usr.getLastName())).trim())
                            .filter(s -> !s.isBlank())
                            .orElse(null);
                    String email = authCredentialRepo.findByUserId(u.getUserId()).stream()
                            .findFirst()
                            .map(c -> c.getEmail())
                            .orElse(null);
                    return new PromoUsageResponse(u.getUserId(), name, email,
                            u.getOrderId(), u.getDiscountApplied(), u.getUsedAt());
                })
                .collect(Collectors.toList());
    }

    @Transactional
    public PromoCodeResponse updatePromoCode(UUID id, CreatePromoCodeRequest req) {
        validateDiscount(req.getDiscountType(), req.getDiscountValue());
        PromoCode pc = promoCodeRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Promo code not found: " + id));
        pc.setDiscountType(req.getDiscountType());
        pc.setDiscountValue(req.getDiscountValue());
        pc.setMinimumOrderAmount(req.getMinimumOrderAmount());
        pc.setMaxUsesTotal(req.getMaxUsesTotal());
        pc.setMaxUsesPerCustomer(req.getMaxUsesPerCustomer());
        pc.setExpiresAt(req.getExpiresAt());
        pc.setDescription(req.getDescription());

        // An admin who narrowed a code used to be told it had worked while the old rules stayed.
        //
        // Absent means "leave it", and that is not a convenience: the dashboard's edit form sends none
        // of these four fields. If absent meant "clear", every edit of WELCOME10 from the dashboard
        // would quietly take off its laptop exclusion and its signup window. An empty list clears.
        if (req.getApplicableProductIds() != null) {
            pc.setApplicableProductIds(jsonOrNull(req.getApplicableProductIds()));
        }
        if (req.getApplicableCategoryIds() != null) {
            pc.setApplicableCategoryIds(jsonOrNull(req.getApplicableCategoryIds()));
        }
        if (req.getExcludedCategoryIds() != null) {
            pc.setExcludedCategoryIds(jsonOrNull(req.getExcludedCategoryIds()));
        }
        if (req.getValidDaysFromSignup() != null) {
            pc.setValidDaysFromSignup(req.getValidDaysFromSignup());
        }
        return toResponse(promoCodeRepo.save(pc));
    }

    private String jsonOrNull(List<UUID> ids) {
        return ids.isEmpty() ? null : toJson(ids);
    }

    @Transactional
    public void deactivate(UUID id) {
        promoCodeRepo.findById(id).ifPresent(pc -> {
            pc.setActive(false);
            promoCodeRepo.save(pc);
        });
    }

    @Async
    public void sendPromoToCustomers(UUID promoCodeId, SendPromoRequest req) {
        PromoCode pc = promoCodeRepo.findById(promoCodeId)
                .orElseThrow(() -> new NoSuchElementException("Promo code not found: " + promoCodeId));

        String title = "Exclusive offer for you!";
        String body = "Use code " + pc.getCode() + " to get "
                + (pc.getDiscountType() == DiscountType.PERCENTAGE
                ? pc.getDiscountValue() + "% off"
                : pc.getDiscountValue() + " off")
                + " your next order!";

        Map<String, String> data = Map.of("promoCode", pc.getCode(), "type", "PROMO");

        int sent = 0;
        if (req.getTargetUserIds() != null && !req.getTargetUserIds().isEmpty()) {
            // Batch fetch instead of N findById calls.
            List<Users> targets = userRepo.findAllById(req.getTargetUserIds());
            for (Users user : targets) {
                sendPromoToUser(user, pc, title, body, data, req);
            }
            sent = targets.size();
        } else {
            // Broadcast to all customers, paged so we never load the whole table at once.
            int pageNum = 0;
            org.springframework.data.domain.Page<Users> page;
            do {
                page = userRepo.findByUserType(Users.UserType.CUSTOMER,
                        org.springframework.data.domain.PageRequest.of(pageNum, 500));
                for (Users user : page.getContent()) {
                    sendPromoToUser(user, pc, title, body, data, req);
                }
                sent += page.getNumberOfElements();
                pageNum++;
            } while (page.hasNext());
        }
        log.info("Promo '{}' sent to {} users", pc.getCode(), sent);
    }

    private void sendPromoToUser(Users user, PromoCode pc, String title, String body,
                                 Map<String, String> data, SendPromoRequest req) {
        try {
            if (req.isSendPush()) {
                pushService.sendToUser(user.getId(), title, body, data);
            }
            if (req.isSendEmail()) {
                String email = authCredentialRepo.findByUserId(user.getId()).stream()
                        .map(c -> c.getEmail())
                        .filter(e -> e != null && !e.isBlank())
                        .findFirst().orElse(null);
                if (email != null) {
                    emailService.sendPromoCodeEmail(email, pc.getCode(), body);
                }
            }
        } catch (Exception e) {
            log.warn("Failed to send promo to user {}: {}", user.getId(), e.getMessage());
        }
    }

    // ── Admin: issue a coupon to ONE user + email only them ──────────────────

    @Transactional
    public PromoCodeResponse issuePersonalCode(IssuePersonalCodeRequest req) {
        validateDiscount(req.getDiscountType(), req.getDiscountValue());
        Users user = userRepo.findById(req.getUserId())
                .orElseThrow(() -> new NoSuchElementException("User not found: " + req.getUserId()));

        int maxUses = (req.getMaxUses() != null && req.getMaxUses() > 0) ? req.getMaxUses() : 1;

        PromoCode pc = new PromoCode();
        pc.setCode(generateUniqueCode("VIP-"));
        pc.setDiscountType(req.getDiscountType());
        pc.setDiscountValue(req.getDiscountValue());
        pc.setMinimumOrderAmount(req.getMinimumOrderAmount());
        pc.setMaxUsesTotal(maxUses);
        pc.setMaxUsesPerCustomer(maxUses);
        pc.setTargetUserId(user.getId());
        pc.setExpiresAt(req.getValidityDays() != null && req.getValidityDays() > 0
                ? Instant.now().plus(req.getValidityDays(), ChronoUnit.DAYS) : null);
        pc.setDescription(req.getDescription() != null && !req.getDescription().isBlank()
                ? req.getDescription() : "Personal offer");
        pc.setActive(true);
        PromoCode saved = promoCodeRepo.save(pc);

        // Notify only this user.
        String body = "Use code " + saved.getCode() + " to get " + offerText(saved) + "!";
        try {
            String email = authCredentialRepo.findByUserId(user.getId()).stream()
                    .map(c -> c.getEmail())
                    .filter(e -> e != null && !e.isBlank())
                    .findFirst().orElse(null);
            if (req.isSendEmail() && email != null) {
                emailService.sendPromoCodeEmail(email, saved.getCode(), body);
            }
            if (req.isSendPush()) {
                pushService.sendToUser(user.getId(), "A gift for you 🎁", body,
                        Map.of("promoCode", saved.getCode(), "type", "PROMO"));
            }
        } catch (Exception e) {
            log.warn("Failed to notify user {} of personal code: {}", user.getId(), e.getMessage());
        }
        return toResponse(saved);
    }

    // ── Customer: redeem tokens for a personal coupon ────────────────────────

    public TokenRedemptionInfoResponse getRedemptionInfo(UUID userId) {
        TokenRedemptionConfig cfg = getOrCreateConfig();
        Integer remaining = cfg.getMaxRedemptionsPerCustomer() == null ? null
                : Math.max(0, cfg.getMaxRedemptionsPerCustomer()
                        - (int) promoCodeRepo.countByTargetUserIdAndRedeemedFromTokensNotNull(userId));
        return new TokenRedemptionInfoResponse(cfg.isEnabled(), cfg.getTokenCost(),
                cfg.getDiscountType(), cfg.getDiscountValue(), remaining);
    }

    @Transactional
    public RedeemTokensResponse redeemTokens(UUID userId) {
        TokenRedemptionConfig cfg = getOrCreateConfig();
        if (!cfg.isEnabled()) {
            throw new IllegalStateException("Token redemption is currently unavailable");
        }

        if (cfg.getMaxRedemptionsPerCustomer() != null
                && promoCodeRepo.countByTargetUserIdAndRedeemedFromTokensNotNull(userId)
                    >= cfg.getMaxRedemptionsPerCustomer()) {
            throw new IllegalStateException("You have reached the maximum number of token redemptions");
        }

        // Atomic conditional debit — guards against concurrent double-spend.
        int debited = userProfilesRepo.debitTokens(userId, cfg.getTokenCost());
        if (debited == 0) {
            throw new IllegalStateException("You don't have enough tokens to redeem");
        }

        PromoCode pc = new PromoCode();
        pc.setCode(generateUniqueCode("RWD-"));
        pc.setDiscountType(cfg.getDiscountType());
        pc.setDiscountValue(cfg.getDiscountValue());
        pc.setMinimumOrderAmount(cfg.getMinimumOrderAmount());
        pc.setMaxUsesTotal(cfg.getMaxUsesPerCoupon());
        pc.setMaxUsesPerCustomer(cfg.getMaxUsesPerCoupon());
        pc.setTargetUserId(userId);
        pc.setRedeemedFromTokens(cfg.getTokenCost());
        pc.setExpiresAt(cfg.getCouponValidityDays() > 0
                ? Instant.now().plus(cfg.getCouponValidityDays(), ChronoUnit.DAYS) : null);
        pc.setDescription("Redeemed for " + cfg.getTokenCost() + " tokens");
        pc.setActive(true);
        promoCodeRepo.save(pc);

        int remainingTokens = userProfilesRepo.findByUserId(userId)
                .map(UserProfiles::getTokens).orElse(0);
        Integer redemptionsRemaining = cfg.getMaxRedemptionsPerCustomer() == null ? null
                : Math.max(0, cfg.getMaxRedemptionsPerCustomer()
                        - (int) promoCodeRepo.countByTargetUserIdAndRedeemedFromTokensNotNull(userId));

        // Best-effort email of the freshly minted code.
        try {
            String email = authCredentialRepo.findByUserId(userId).stream()
                    .map(c -> c.getEmail())
                    .filter(e -> e != null && !e.isBlank())
                    .findFirst().orElse(null);
            if (email != null) {
                emailService.sendPromoCodeEmail(email, pc.getCode(), offerText(pc));
            }
        } catch (Exception e) {
            log.warn("Failed to email redeemed code to user {}: {}", userId, e.getMessage());
        }

        return new RedeemTokensResponse(pc.getCode(), pc.getDiscountType(), pc.getDiscountValue(),
                pc.getMinimumOrderAmount(), pc.getExpiresAt(), remainingTokens, redemptionsRemaining);
    }

    // ── Admin: token-redemption configuration ────────────────────────────────

    @Transactional
    public TokenRedemptionConfig getOrCreateConfig() {
        return tokenConfigRepo.findTopByOrderByUpdatedAtAsc()
                .orElseGet(() -> tokenConfigRepo.save(new TokenRedemptionConfig()));
    }

    @Transactional
    public TokenRedemptionConfigDto updateConfig(TokenRedemptionConfigDto dto) {
        validateDiscount(dto.getDiscountType(), dto.getDiscountValue());
        if (dto.getTokenCost() <= 0) {
            throw new IllegalArgumentException("Token cost must be greater than 0");
        }
        if (dto.getMaxUsesPerCoupon() <= 0) {
            throw new IllegalArgumentException("Max uses per coupon must be at least 1");
        }
        if (dto.getCouponValidityDays() < 0) {
            throw new IllegalArgumentException("Coupon validity days cannot be negative");
        }
        if (dto.getMaxRedemptionsPerCustomer() != null && dto.getMaxRedemptionsPerCustomer() < 0) {
            throw new IllegalArgumentException("Max redemptions per customer cannot be negative");
        }
        TokenRedemptionConfig cfg = getOrCreateConfig();
        cfg.setEnabled(dto.isEnabled());
        cfg.setTokenCost(dto.getTokenCost());
        cfg.setDiscountType(dto.getDiscountType());
        cfg.setDiscountValue(dto.getDiscountValue());
        cfg.setMinimumOrderAmount(dto.getMinimumOrderAmount());
        cfg.setCouponValidityDays(dto.getCouponValidityDays());
        cfg.setMaxUsesPerCoupon(dto.getMaxUsesPerCoupon());
        cfg.setMaxRedemptionsPerCustomer(dto.getMaxRedemptionsPerCustomer());
        return TokenRedemptionConfigDto.from(tokenConfigRepo.save(cfg));
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private String offerText(PromoCode pc) {
        return pc.getDiscountType() == DiscountType.PERCENTAGE
                ? pc.getDiscountValue().stripTrailingZeros().toPlainString() + "% off your next order"
                : pc.getDiscountValue().stripTrailingZeros().toPlainString() + " off your next order";
    }

    private String generateUniqueCode(String prefix) {
        for (int attempt = 0; attempt < 12; attempt++) {
            StringBuilder sb = new StringBuilder(prefix);
            for (int i = 0; i < 8; i++) {
                sb.append(CODE_ALPHABET.charAt(RNG.nextInt(CODE_ALPHABET.length())));
            }
            String code = sb.toString();
            if (!promoCodeRepo.existsByCodeIgnoreCase(code)) {
                return code;
            }
        }
        throw new IllegalStateException("Could not generate a unique promo code, please retry");
    }

    private void validateDiscount(DiscountType type, BigDecimal value) {
        // Bean Validation already rejects null / <= 0 on the DTO (@NotNull, @DecimalMin("0.01")).
        // The percentage upper bound is type-dependent, so it is enforced here.
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Discount value must be greater than 0");
        }
        if (type == DiscountType.PERCENTAGE && value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("Percentage discount cannot exceed 100");
        }
    }

    /**
     * @param covered    what the lines this code applies to add up to
     * @param fixedValue a FIXED code's value in the basket's currency; unused for a percentage
     */
    private BigDecimal calculateDiscount(PromoCode pc, BigDecimal covered, BigDecimal fixedValue) {
        BigDecimal discount;
        if (pc.getDiscountType() == DiscountType.PERCENTAGE) {
            discount = covered.multiply(pc.getDiscountValue())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        } else {
            discount = fixedValue;
        }
        // Clamp to [0, covered]: a discount can never be negative nor exceed the lines it applies to.
        if (discount.compareTo(BigDecimal.ZERO) < 0) {
            return BigDecimal.ZERO;
        }
        return discount.min(covered);
    }

    private PromoCodeResponse toResponse(PromoCode pc) {
        PromoCodeResponse r = new PromoCodeResponse();
        r.setId(pc.getId());
        r.setCode(pc.getCode());
        r.setDiscountType(pc.getDiscountType());
        r.setDiscountValue(pc.getDiscountValue());
        r.setMinimumOrderAmount(pc.getMinimumOrderAmount());
        r.setMaxUsesTotal(pc.getMaxUsesTotal());
        r.setMaxUsesPerCustomer(pc.getMaxUsesPerCustomer());
        r.setTotalUsed(usageRepo.countByPromoCode(pc));
        r.setExpiresAt(pc.getExpiresAt());
        r.setTargetUserId(pc.getTargetUserId());
        r.setActive(pc.isActive());
        r.setDescription(pc.getDescription());
        r.setCreatedAt(pc.getCreatedAt());
        return r;
    }

    private List<UUID> parseUuidList(String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            return objectMapper.readValue(json, new TypeReference<List<UUID>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "[]";
        }
    }
}
