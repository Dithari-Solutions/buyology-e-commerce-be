package com.buyology.ecommerce.order.service;

import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The order confirmation and status emails link to the store set in WEB_BASE_URL, like every other email.
 * Their "Track your order" link was a constant, https://buyology.online, whatever the setting said.
 */
class OrderEmailLinkTest {

    private static final Path SOURCE = Path.of("src/main/java/com/buyology/ecommerce/order/service/OrderService.java");

    /** storefrontBase() of an OrderService whose app.web-base-url is {@code configured}. */
    private static String base(String configured) throws Exception {
        OrderService service = new ObjenesisStd().newInstance(OrderService.class);
        ReflectionTestUtils.setField(service, "storefrontUrl", configured);
        Method method = OrderService.class.getDeclaredMethod("storefrontBase");
        method.setAccessible(true);
        return (String) method.invoke(service);
    }

    @Test
    void theLinksFollowTheConfiguredStore() throws Exception {
        assertEquals("https://dithari.com", base("https://dithari.com"));
        assertEquals("https://dithari.com", base(" https://dithari.com/ "));
    }

    @Test
    void anUnsetSettingKeepsTheStoreTheLinksAlwaysUsed() throws Exception {
        assertEquals("https://buyology.online", base(""));
        assertEquals("https://buyology.online", base(null));
    }

    @Test
    void bothOrderEmailsBuildTheirLinkFromIt() throws Exception {
        String source = Files.readString(SOURCE);

        assertFalse(source.contains("STOREFRONT_URL"), "the constant is gone");
        assertEquals(2, source.split("storefrontBase\\(\\) \\+ \"/en/orders/\"", -1).length - 1,
                "the confirmation and the status email");
    }
}
