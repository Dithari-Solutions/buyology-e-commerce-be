package com.buyology.ecommerce.common.exception;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.payment.exception.PaymentGatewayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A shopper must not read what the payment gateway said about us.
 *
 * <p>Paymob's raw error body used to go straight into the API response, which shows a stranger the
 * gateway's internals. The reason still has to be findable, so the response carries a reference and
 * the log carries the detail under the same reference.
 */
class GatewayErrorTextTest {

    private static final String RAW = "Payment provider rejected the request (400 BAD_REQUEST): "
            + "{\"detail\":\"integration 4097558 is not active for merchant 1854248\"}";
    private static final Pattern REFERENCE = Pattern.compile("[0-9A-F]{8}");

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @BeforeEach
    void capture() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void release() {
        logger.detachAppender(logs);
        SecurityContextHolder.clearContext();
    }

    private void signedInAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "user", "n/a", List.of(new SimpleGrantedAuthority(role))));
    }

    private ResponseEntity<ApiResponse<Void>> failure() {
        return handler.handlePaymentGateway(new PaymentGatewayException(RAW, null));
    }

    @Test
    void aShopperGetsAGenericMessageWithAReference() {
        signedInAs("ROLE_CUSTOMER");

        ResponseEntity<ApiResponse<Void>> response = failure();

        assertEquals(502, response.getStatusCode().value(), "the status clients already handle");
        String message = response.getBody().getMessage();
        assertFalse(message.contains("4097558"), message);
        assertFalse(message.contains("rejected the request"), message);
        assertTrue(REFERENCE.matcher(message).find(), message);
    }

    @Test
    void anAnonymousCallerGetsTheGenericMessageToo() {
        assertFalse(failure().getBody().getMessage().contains("4097558"));
    }

    @Test
    void theLogHoldsTheDetailUnderTheSameReference() {
        signedInAs("ROLE_CUSTOMER");

        Matcher reference = REFERENCE.matcher(failure().getBody().getMessage());
        assertTrue(reference.find());

        String logged = logs.list.get(0).getFormattedMessage();
        assertTrue(logged.contains(reference.group()), logged);
        assertTrue(logged.contains("4097558"), "support finds the reason by the reference: " + logged);
    }

    @Test
    void anAdminKeepsTheGatewaysReasonBecauseTheDashboardActsOnIt() {
        signedInAs("ROLE_ADMIN");

        assertTrue(failure().getBody().getMessage().contains("4097558"),
                "staff tell a wrong id from a credentials problem by what Paymob said");
    }
}
