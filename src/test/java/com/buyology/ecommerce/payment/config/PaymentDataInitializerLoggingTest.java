package com.buyology.ecommerce.payment.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.repository.PaymentMethodConfigRepository;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Boot must not write any part of the Paymob key to the log.
 *
 * <p>The line still has to answer the two questions it exists for: is the loaded value truncated,
 * and is it the key we think it is. A fingerprint answers both, and it also lets the owner compare a
 * key from git history against the live one without any character of it reaching the log.
 */
class PaymentDataInitializerLoggingTest {

    private static final String API_KEY = "ZXlKaGJHY2lPaUpJVXpVeE1pSXNJblI1Y0NJNklrcFhWQ0o5abcd1234";

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(PaymentDataInitializer.class);

    @BeforeEach
    void capture() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void release() {
        logger.detachAppender(logs);
    }

    private String bootWith(String apiKey) {
        PaymobProperties props = new PaymobProperties();
        props.setApiKey(apiKey);
        PaymentProviderRepository providers = mock(PaymentProviderRepository.class);
        when(providers.findByName("PAYMOB")).thenReturn(Optional.of(new PaymentProvider()));
        PaymentMethodConfigRepository methods = mock(PaymentMethodConfigRepository.class);
        when(methods.findByProviderAndMethodType(any(), any())).thenReturn(Optional.empty());

        new PaymentDataInitializer(providers, methods, props).run(null);

        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n"));
    }

    @Test
    void bootLogsNoPartOfTheKey() {
        String logged = bootWith(API_KEY);

        assertFalse(logged.contains(API_KEY.substring(0, 6)), "not its first characters");
        assertFalse(logged.contains(API_KEY.substring(API_KEY.length() - 4)), "not its last characters");
    }

    @Test
    void bootStillSaysWhichKeyIsLoadedAndHowLongItIs() throws Exception {
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(API_KEY.getBytes(StandardCharsets.UTF_8))).substring(0, 12);

        String logged = bootWith(API_KEY);

        assertTrue(logged.contains(fingerprint), logged);
        assertTrue(logged.contains("length=" + API_KEY.length()), logged);
    }
}
