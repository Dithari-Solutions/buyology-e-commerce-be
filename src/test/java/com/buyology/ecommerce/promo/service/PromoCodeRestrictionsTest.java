package com.buyology.ecommerce.promo.service;

import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.OpenCartLine;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.promo.domain.DiscountType;
import com.buyology.ecommerce.promo.domain.PromoCode;
import com.buyology.ecommerce.promo.dto.CreatePromoCodeRequest;
import com.buyology.ecommerce.promo.dto.ValidatePromoCodeResponse;
import com.buyology.ecommerce.promo.repository.PromoCodeRepository;
import com.buyology.ecommerce.promo.repository.PromoCodeUsageRepository;
import com.buyology.ecommerce.promo.service.PromoCodeService.PromoLine;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Pins what a code's restrictions mean, on both the order and the preview.
 *
 * <p>Three findings. {@code applicableCategoryIds} was saved and never read, so a category code worked
 * sitewide. {@code applicableProductIds} needed one matching item and the discount then ran on the whole
 * subtotal, so 50% off a 20 AED accessory took 50% off the laptop beside it. And
 * {@code updatePromoCode} ignored the restriction fields, so an admin who narrowed a code was told it
 * had worked while the old rules stayed.
 *
 * <p>The preview matters as much as the order. The checkout shows what {@code /api/promo/validate}
 * returned, and a preview that promises more than the order grants is a customer charged more than
 * the screen said.
 */
class PromoCodeRestrictionsTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID LAPTOP = UUID.randomUUID();
    private static final UUID CABLE = UUID.randomUUID();
    private static final UUID LAPTOPS = UUID.randomUUID();
    private static final UUID ACCESSORIES = UUID.randomUUID();
    private static final UUID COMPUTERS = UUID.randomUUID();
    private static final BigDecimal LAPTOP_PRICE = new BigDecimal("2000.00");
    private static final BigDecimal CABLE_PRICE = new BigDecimal("20.00");
    private static final BigDecimal BOTH = LAPTOP_PRICE.add(CABLE_PRICE);

    private final PromoCodeRepository promos = mock(PromoCodeRepository.class);
    private final PromoCodeUsageRepository usages = mock(PromoCodeUsageRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final CartItemRepository cartItems = mock(CartItemRepository.class);
    private final CurrencyExchangeService currency = mock(CurrencyExchangeService.class);
    private final UserProfilesRepository profiles = mock(UserProfilesRepository.class);
    private final ObjectMapper json = new ObjectMapper();

    private final List<OpenCartLine> openCart = new ArrayList<>();

    private PromoCodeService service(String amountCurrency) {
        return new PromoCodeService(promos, usages, null, null, null, null, json, null, profiles, products,
                cartItems, currency, amountCurrency);
    }

    private final PromoCodeService service = service("");

    @BeforeEach
    void setUp() {
        // Each product's own category first, then its ancestors, as the query returns them.
        when(products.findCategoryLineageByProductIds(anyList())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(0);
            List<Object[]> rows = new ArrayList<>();
            if (ids.contains(LAPTOP)) rows.add(new Object[]{LAPTOP, LAPTOPS, COMPUTERS, null, null});
            if (ids.contains(CABLE)) rows.add(new Object[]{CABLE, ACCESSORIES, null, null, null});
            return rows;
        });
        when(cartItems.findOpenCartLinesByUserId(CUSTOMER)).thenReturn(openCart);
        when(currency.convert(any(), eq("AED"), eq("INR")))
                .thenAnswer(call -> call.<BigDecimal>getArgument(0).multiply(new BigDecimal("23")));
    }

    private PromoCode code(DiscountType type, String value) {
        PromoCode code = new PromoCode();
        ReflectionTestUtils.setField(code, "id", UUID.randomUUID());
        code.setCode("SAVE");
        code.setDiscountType(type);
        code.setDiscountValue(new BigDecimal(value));
        code.setActive(true);
        when(promos.findByCodeIgnoreCaseAndIsActiveTrue("SAVE")).thenReturn(Optional.of(code));
        return code;
    }

    private String list(UUID... ids) throws Exception {
        return json.writeValueAsString(List.of(ids));
    }

    private static List<PromoLine> laptopAndCable() {
        return List.of(new PromoLine(LAPTOP, LAPTOP_PRICE), new PromoLine(CABLE, CABLE_PRICE));
    }

    private ValidatePromoCodeResponse order(List<PromoLine> lines) {
        BigDecimal subtotal = lines.stream().map(PromoLine::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        return service.validateForOrder("SAVE", CUSTOMER, subtotal, "AED", lines);
    }

    private void cartHolds(String currencyCode) {
        UUID cart = UUID.randomUUID();
        openCart.add(new OpenCartLine(cart, currencyCode, LAPTOP, LAPTOP_PRICE));
        openCart.add(new OpenCartLine(cart, currencyCode, CABLE, CABLE_PRICE));
    }

    private static void assertDiscount(String expected, ValidatePromoCodeResponse response) {
        assertTrue(response.isValid(), response.getMessage());
        assertEquals(0, new BigDecimal(expected).compareTo(response.getDiscountAmount()),
                "discount was " + response.getDiscountAmount());
    }

    // ── A code with no restrictions behaves exactly as it did ─────────────────

    @Test
    void anUnrestrictedCodeDiscountsTheWholeBasket() {
        code(DiscountType.PERCENTAGE, "10");

        assertDiscount("202.00", order(laptopAndCable()));
    }

    @Test
    void anUnrestrictedPreviewNeedsNoCartAndNoCategories() {
        code(DiscountType.PERCENTAGE, "10");

        assertDiscount("202.00", service.validateAndCalculate("SAVE", CUSTOMER, BOTH, List.of(LAPTOP, CABLE)));

        verifyNoInteractions(cartItems);
        verify(products, never()).findCategoryLineageByProductIds(anyList());
    }

    // ── Product restrictions: the discount follows the eligible lines ─────────

    @Test
    void aProductCodeDiscountsOnlyThatProductsLine() {
        // The audit's case: 50% off a 20 AED accessory must not take 50% off the laptop beside it.
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));

        assertDiscount("10.00", order(laptopAndCable()));
    }

    @Test
    void aFixedDiscountCannotExceedTheLinesItAppliesTo() {
        code(DiscountType.FIXED_AMOUNT, "100").setApplicableProductIds(safe(CABLE));

        assertDiscount("20.00", order(laptopAndCable()));
    }

    @Test
    void aProductCodeOnABasketWithoutThatProductIsRefused() {
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));

        ValidatePromoCodeResponse refused = order(List.of(new PromoLine(LAPTOP, LAPTOP_PRICE)));

        assertFalse(refused.isValid());
        assertEquals("Promo code is not applicable to the selected products", refused.getMessage());
    }

    // ── Category restrictions, which were saved and never read ────────────────

    @Test
    void aCategoryCodeIsRefusedOutsideItsCategory() {
        code(DiscountType.PERCENTAGE, "50").setApplicableCategoryIds(safe(ACCESSORIES));

        assertFalse(order(List.of(new PromoLine(LAPTOP, LAPTOP_PRICE))).isValid());
    }

    @Test
    void aCategoryCodeDiscountsOnlyItsCategorysLines() {
        code(DiscountType.PERCENTAGE, "50").setApplicableCategoryIds(safe(ACCESSORIES));

        assertDiscount("10.00", order(laptopAndCable()));
    }

    @Test
    void aCodeOnAParentCategoryCoversTheProductsUnderIt() {
        // Products sit on the deepest category. A code on "Computers" not reaching a laptop filed under
        // "Computers > Laptops" would read to an honest customer as the code being broken.
        code(DiscountType.PERCENTAGE, "10").setApplicableCategoryIds(safe(COMPUTERS));

        assertDiscount("200.00", order(laptopAndCable()));
    }

    @Test
    void whenAProductListAndACategoryListAreBothSetALineMustSatisfyBoth() {
        // The fields each say "null means all", so each is a restriction and both have to hold.
        PromoCode code = code(DiscountType.PERCENTAGE, "50");
        code.setApplicableProductIds(safe(LAPTOP, CABLE));
        code.setApplicableCategoryIds(safe(ACCESSORIES));

        assertDiscount("10.00", order(laptopAndCable()));
    }

    @Test
    void excludedCategoriesStillRefuseTheWholeBasket() {
        code(DiscountType.PERCENTAGE, "10").setExcludedCategoryIds(safe(LAPTOPS));

        ValidatePromoCodeResponse refused = order(laptopAndCable());

        assertFalse(refused.isValid());
        assertTrue(refused.getMessage().contains("laptops"), refused.getMessage());
    }

    @Test
    void anExclusionOnAParentCategoryReachesProductsFiledUnderIt() {
        // A product sits on its deepest category, so an exclusion on "Computers" has to climb to it,
        // exactly as a code restricted to "Computers" does.
        code(DiscountType.PERCENTAGE, "10").setExcludedCategoryIds(safe(COMPUTERS));

        assertFalse(order(laptopAndCable()).isValid());
    }

    @Test
    void anExclusionElsewhereInTheTreeRefusesNothing() {
        code(DiscountType.PERCENTAGE, "10").setExcludedCategoryIds(safe(UUID.randomUUID()));

        assertTrue(order(laptopAndCable()).isValid());
    }

    // ── The preview must promise what the order will grant ────────────────────

    @Test
    void thePreviewOfAMixedBasketPricesTheEligibleLinesFromTheCart() {
        // The request only carries a total and ids, and released clients cannot send more.
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));
        cartHolds("AED");

        assertDiscount("10.00", service.validateAndCalculate("SAVE", CUSTOMER, BOTH, List.of(LAPTOP, CABLE)));
    }

    @Test
    void thePreviewOfBuyNowNeedsNoCartBecauseEverythingIsEligible() {
        // One product, so the amount the client sent IS the eligible amount, and it is not in a cart.
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));

        assertDiscount("10.00", service.validateAndCalculate("SAVE", CUSTOMER, CABLE_PRICE, List.of(CABLE)));
    }

    @Test
    void thePreviewRefusesABasketWithNothingEligible() {
        code(DiscountType.PERCENTAGE, "50").setApplicableCategoryIds(safe(ACCESSORIES));

        assertFalse(service.validateAndCalculate("SAVE", CUSTOMER, LAPTOP_PRICE, List.of(LAPTOP)).isValid());
    }

    @Test
    void aPreviewWithNoProductIdsIsJudgedOnTheCartRatherThanWavedThrough() {
        // Omitting the ids used to skip the product check altogether.
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));
        cartHolds("AED");

        assertDiscount("10.00", service.validateAndCalculate("SAVE", CUSTOMER, BOTH, null));
    }

    @Test
    void aPreviewOfARestrictedCodeWithNoBasketAtAllIsRefused() {
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));

        assertFalse(service.validateAndCalculate("SAVE", CUSTOMER, BOTH, List.of()).isValid());
    }

    @Test
    void aPreviewReadsOnlyTheNewestOpenCart() {
        // Rows arrive newest first. A second open cart must not be counted into this basket.
        code(DiscountType.PERCENTAGE, "50").setApplicableProductIds(safe(CABLE));
        cartHolds("AED");
        openCart.add(new OpenCartLine(UUID.randomUUID(), "AED", CABLE, new BigDecimal("900.00")));

        assertDiscount("10.00", service.validateAndCalculate("SAVE", CUSTOMER, BOTH, List.of(LAPTOP, CABLE)));
    }

    private String safe(UUID... ids) {
        try {
            return list(ids);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ── Updating a code ──────────────────────────────────────────────────────

    private CreatePromoCodeRequest update() {
        CreatePromoCodeRequest request = new CreatePromoCodeRequest();
        request.setCode("SAVE");
        request.setDiscountType(DiscountType.PERCENTAGE);
        request.setDiscountValue(new BigDecimal("10"));
        return request;
    }

    private PromoCode stored() {
        PromoCode code = code(DiscountType.PERCENTAGE, "10");
        when(promos.findById(code.getId())).thenReturn(Optional.of(code));
        when(promos.save(any(PromoCode.class))).thenAnswer(call -> call.getArgument(0));
        return code;
    }

    @Test
    void narrowingACodeIsSaved() throws Exception {
        PromoCode code = stored();
        CreatePromoCodeRequest request = update();
        request.setApplicableProductIds(List.of(CABLE));
        request.setApplicableCategoryIds(List.of(ACCESSORIES));
        request.setExcludedCategoryIds(List.of(LAPTOPS));
        request.setValidDaysFromSignup(7);

        service.updatePromoCode(code.getId(), request);

        assertEquals(list(CABLE), code.getApplicableProductIds());
        assertEquals(list(ACCESSORIES), code.getApplicableCategoryIds());
        assertEquals(list(LAPTOPS), code.getExcludedCategoryIds());
        assertEquals(7, code.getValidDaysFromSignup());
    }

    @Test
    void anEditThatDoesNotMentionARestrictionLeavesItAlone() throws Exception {
        // The dashboard's edit form sends none of these fields. If absent meant "clear", every edit of
        // WELCOME10 from the dashboard would quietly remove its laptop exclusion and its 7-day window.
        PromoCode code = stored();
        code.setExcludedCategoryIds(list(LAPTOPS));
        code.setApplicableProductIds(list(CABLE));
        code.setApplicableCategoryIds(list(ACCESSORIES));
        code.setValidDaysFromSignup(7);

        service.updatePromoCode(code.getId(), update());

        assertEquals(list(LAPTOPS), code.getExcludedCategoryIds());
        assertEquals(list(CABLE), code.getApplicableProductIds());
        assertEquals(list(ACCESSORIES), code.getApplicableCategoryIds());
        assertEquals(7, code.getValidDaysFromSignup());
    }

    @Test
    void anEmptyListClearsARestriction() throws Exception {
        PromoCode code = stored();
        code.setApplicableProductIds(list(CABLE));
        CreatePromoCodeRequest request = update();
        request.setApplicableProductIds(List.of());

        service.updatePromoCode(code.getId(), request);

        assertNull(code.getApplicableProductIds());
    }

    // ── What currency a code's numbers are in ─────────────────────────────────

    private ValidatePromoCodeResponse inrOrder(PromoCodeService promoService, String subtotal) {
        BigDecimal amount = new BigDecimal(subtotal);
        return promoService.validateForOrder("SAVE", CUSTOMER, amount, "INR", List.of(new PromoLine(CABLE, amount)));
    }

    @Test
    void withNoCurrencyDeclaredAmountsAreComparedAsTheyStand() {
        // The default, and deliberately today's behaviour. Nothing records what a code's number is in,
        // so converting needs somebody to say; see the setting's comment in application-prod.properties.
        code(DiscountType.FIXED_AMOUNT, "50").setMinimumOrderAmount(new BigDecimal("500"));

        assertDiscount("50", inrOrder(service, "600"));
        verifyNoInteractions(currency);
    }

    @Test
    void onceDeclaredAMinimumIsJudgedInTheOrdersCurrency() {
        // A 500 AED minimum is about 11,500 INR. Compared raw it was about 22 AED.
        code(DiscountType.PERCENTAGE, "10").setMinimumOrderAmount(new BigDecimal("500"));
        PromoCodeService declared = service("AED");

        ValidatePromoCodeResponse refused = inrOrder(declared, "600");

        assertFalse(refused.isValid());
        assertTrue(refused.getMessage().contains("11500") && refused.getMessage().contains("INR"),
                "the shopper is told the figure in their own currency: " + refused.getMessage());
        assertTrue(inrOrder(declared, "12000").isValid());
    }

    @Test
    void onceDeclaredAFixedDiscountIsConvertedToTheOrdersCurrency() {
        code(DiscountType.FIXED_AMOUNT, "50");

        assertDiscount("1150", inrOrder(service("AED"), "20000"));
    }

    @Test
    void anAedOrderIsNeverConverted() {
        code(DiscountType.FIXED_AMOUNT, "50").setMinimumOrderAmount(new BigDecimal("500"));

        assertDiscount("50", service("AED").validateForOrder("SAVE", CUSTOMER, new BigDecimal("600"), "AED",
                List.of(new PromoLine(CABLE, new BigDecimal("600")))));
        verifyNoInteractions(currency);
    }

    @Test
    void aPercentageWithNoMinimumNeedsNoRateAtAll() {
        when(currency.convert(any(), any(), any())).thenThrow(new IllegalStateException("provider down"));
        code(DiscountType.PERCENTAGE, "10");

        assertDiscount("60.00", inrOrder(service("AED"), "600"));
    }

    @Test
    void withNoRateAvailableTheCodeIsRefusedInsteadOfGuessed() {
        when(currency.convert(any(), any(), any())).thenThrow(new IllegalStateException("provider down"));
        code(DiscountType.FIXED_AMOUNT, "50");

        assertFalse(inrOrder(service("AED"), "20000").isValid());
    }

    @Test
    void thePreviewFindsTheCurrencyInTheCart() {
        code(DiscountType.FIXED_AMOUNT, "50");
        cartHolds("INR");

        assertDiscount("1150", service("AED").validateAndCalculate("SAVE", CUSTOMER, new BigDecimal("20000"),
                List.of(CABLE)));
    }

    @Test
    void aBuyNowPreviewWithNoCartFallsBackToTheShoppersCurrency() {
        code(DiscountType.FIXED_AMOUNT, "50");
        UserProfiles profile = new UserProfiles();
        profile.setPreferredCurrency("INR");
        when(profiles.findByUserId(CUSTOMER)).thenReturn(Optional.of(profile));

        assertDiscount("1150", service("AED").validateAndCalculate("SAVE", CUSTOMER, new BigDecimal("20000"),
                List.of(CABLE)));
    }
}
