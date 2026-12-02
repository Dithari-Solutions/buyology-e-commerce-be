package com.buyology.ecommerce.payment.controller;

import com.buyology.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Paymob reads only the status: 200 ends the delivery, and anything else sends it again. */
class PaymentWebhookControllerTest {

    private static final String BODY = "{\"hmac\":\"from-the-body\",\"obj\":{\"id\":1}}";

    private final PaymentService payments = mock(PaymentService.class);
    private final PaymentWebhookController controller = new PaymentWebhookController(payments);

    private static MockHttpServletRequest callback() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/payments/webhook");
        request.setContent(BODY.getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");
        return request;
    }

    @Test
    void aFinishedDeliveryAnswers200() throws Exception {
        when(payments.handleWebhook(any(), any(), any())).thenReturn(true);

        assertEquals(200, controller.receiveWebhook(null, callback()).getStatusCode().value());
    }

    @Test
    void aSuccessThatCouldNotBeConfirmedAsksPaymobToDeliverAgain() throws Exception {
        when(payments.handleWebhook(any(), any(), any())).thenReturn(false);

        assertEquals(503, controller.receiveWebhook(null, callback()).getStatusCode().value());
    }

    @Test
    void theSignatureAndSourceReachTheService() throws Exception {
        when(payments.handleWebhook(any(), any(), any())).thenReturn(true);

        controller.receiveWebhook(null, callback());
        verify(payments).handleWebhook(BODY, "from-the-body", "203.0.113.9");

        controller.receiveWebhook("from-the-query", callback());
        verify(payments).handleWebhook(eq(BODY), eq("from-the-query"), any());
    }
}
