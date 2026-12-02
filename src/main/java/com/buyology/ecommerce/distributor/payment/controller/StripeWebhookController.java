package com.buyology.ecommerce.distributor.payment.controller;

import com.buyology.ecommerce.distributor.payment.service.DistributorStripeService;
import com.buyology.ecommerce.distributor.payment.service.DistributorStripeService.WebhookOutcome;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

/**
 * Stripe's webhook for distributor card payments. Public (no JWT), because Stripe calls it; the
 * {@code Stripe-Signature} HMAC is what authenticates it, and WebhookBodyLimitFilter bounds the body first.
 * The raw bytes are read as received: the signature covers exactly them.
 */
@RestController
public class StripeWebhookController {

    private final DistributorStripeService stripeService;

    public StripeWebhookController(DistributorStripeService stripeService) {
        this.stripeService = stripeService;
    }

    @PostMapping("/api/payments/stripe/webhook")
    public ResponseEntity<Map<String, String>> receive(
            @RequestHeader(value = "Stripe-Signature", required = false) String signature,
            HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readAllBytes();
        WebhookOutcome outcome = stripeService.handleWebhook(body, signature);
        return ResponseEntity.status(outcome.status()).body(Map.of("received", outcome.outcome()));
    }
}
