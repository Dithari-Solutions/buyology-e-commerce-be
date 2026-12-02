package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.payment.config.PaymobProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Where a customer lands after paying, carrying Paymob's signed parameters, is ours to decide.
 *
 * <p>The allowlist is the API's own CORS list, on purpose. A browser client can only start a payment
 * from an origin on that list, so every storefront and region is already there and a new market
 * cannot be forgotten in a second place. The mobile app has no origin of its own: it returns through
 * {@code https://buyology.online}, because Paymob refuses a custom app scheme.
 */
class PaymentRedirectPolicyTest {

    private static final String DEFAULT = "https://buyology.online/en/payment/callback";
    /** The deploy guide for the Dithari store adds these to CORS_ALLOWED_ORIGINS. */
    private static final String CORS = "https://dashboard.buyology.online,https://dithari.com,https://in.dithari.com";

    private final PaymentRedirectPolicy policy = policy(CORS, "https://buyology.online");

    private static PaymentRedirectPolicy policy(String cors, String webBaseUrl) {
        PaymobProperties properties = new PaymobProperties();
        properties.setRedirectionUrl(DEFAULT);
        return new PaymentRedirectPolicy(properties, cors, webBaseUrl);
    }

    /** What each live client really sends, copied from how it builds the URL. */
    @ParameterizedTest
    @ValueSource(strings = {
            // storefront checkout, repay and B2B quote
            "https://buyology.online/en/payment/callback?orderId=0a0b0c0d-0000-4000-8000-000000000001",
            "https://buyology.online/az/payment/callback",
            // storefront refund, repair and sell courier fees
            "https://buyology.online/en/payment/callback?kind=courier-fee&refundId=1",
            "https://buyology.online/ar/payment/callback?kind=repair-courier-fee&repairId=1",
            "https://buyology.online/en/payment/callback?kind=sell-courier-fee&sellRequestId=1",
            // installed mobile app, and its courier fee
            "https://buyology.online/en/payment/callback?orderId=1&app=mobile&scheme=buyology",
            "https://buyology.online/en/payment/callback?orderId=1&app=mobile&scheme=buyology&kind=courier-fee",
            // v2 store and every regional host of it
            "https://v2.buyology.online/payment/callback",
            "https://in.buyology.online/payment/callback",
            "https://sa.buyology.online/payment/callback",
            "https://bh.buyology.online/payment/callback",
            "https://qa.buyology.online/payment/callback",
            "https://om.buyology.online/payment/callback",
            "https://az.buyology.online/payment/callback?kind=courier-fee&orderId=1",
            "https://web.buyology.online/payment/callback",
            // Dithari store, through CORS_ALLOWED_ORIGINS
            "https://dithari.com/payment/callback",
            "https://in.dithari.com/payment/callback?kind=repair-courier-fee&repairId=1",
    })
    void everyLiveClientKeepsItsOwnReturnPage(String url) {
        assertEquals(url, policy.resolve(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://evil.example/phish",
            "https://buyology.online.evil.example/en/payment/callback",
            "https://evilbuyology.online/en/payment/callback",
            "https://buyology.online@evil.example/en/payment/callback",
            "https://user:pass@buyology.online/en/payment/callback",
            "http://buyology.online/en/payment/callback",
            "https://buyology.online:8443/en/payment/callback",
            "//evil.example/en/payment/callback",
            "/en/payment/callback",
            "javascript:alert(1)",
            "data:text/html,hello",
            "buyology://payment-status",
            "https://evil.example\\@buyology.online/",
            "https://evil.example#https://buyology.online/",
            "https://buyology.online\t.evil.example/",
            "not a url",
    })
    void anythingElseIsIgnoredInFavourOfTheConfiguredPage(String url) {
        assertEquals(DEFAULT, policy.resolve(url));
    }

    @Test
    void hostCaseAndTheDefaultPortDoNotMatter() {
        assertEquals("https://BUYOLOGY.online/en/payment/callback",
                policy.resolve("https://BUYOLOGY.online/en/payment/callback"));
        assertEquals("https://buyology.online:443/en/payment/callback",
                policy.resolve("https://buyology.online:443/en/payment/callback"));
    }

    @Test
    void noRequestMeansTheConfiguredPageAsBefore() {
        assertEquals(DEFAULT, policy.resolve(null));
        assertEquals(DEFAULT, policy.resolve("  "));
    }

    @Test
    void theConfiguredPagesOwnHostIsAlwaysAllowed() {
        PaymobProperties properties = new PaymobProperties();
        properties.setRedirectionUrl("https://pay.example.org/return");
        PaymentRedirectPolicy configured =
                new PaymentRedirectPolicy(properties, CORS, "https://shop.example.org");

        assertEquals("https://pay.example.org/other", configured.resolve("https://pay.example.org/other"));
        assertEquals("https://shop.example.org/return", configured.resolve("https://shop.example.org/return"));
    }

    @Test
    void aMissingConfiguredPageDoesNotStopStartup() {
        PaymobProperties properties = new PaymobProperties();

        assertNull(new PaymentRedirectPolicy(properties, CORS, null).resolve("https://evil.example/"));
    }
}
