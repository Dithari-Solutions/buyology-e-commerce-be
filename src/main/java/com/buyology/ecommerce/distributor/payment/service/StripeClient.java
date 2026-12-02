package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * The three Stripe REST calls the distributor payments need, over plain HTTPS with the secret key (no
 * Stripe SDK: the build runs offline). Card details never pass through here: the dashboard confirms the
 * PaymentIntent with Stripe.js and its publishable key.
 */
@Component
public class StripeClient {

    private static final Logger log = LoggerFactory.getLogger(StripeClient.class);

    public record Intent(String id, String clientSecret, String status) {}

    public static class StripeException extends RuntimeException {
        public StripeException(String message) { super(message); }
    }

    private final StripeProperties props;
    private final ObjectMapper objectMapper;
    private final HttpClient http;

    public StripeClient(StripeProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /** POST /v1/payment_intents for a card payment. {@code idempotencyKey} makes a retried call create one intent. */
    public Intent createPaymentIntent(long amountMinor, String currency, String description, Map<String, String> metadata,
                                      String idempotencyKey) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("amount", Long.toString(amountMinor));
        form.put("currency", currency.toLowerCase());
        form.put("payment_method_types[]", "card");
        form.put("description", description);
        metadata.forEach((key, value) -> form.put("metadata[" + key + "]", value));
        JsonNode body = call("POST", "/v1/payment_intents", form, idempotencyKey);
        return new Intent(text(body, "id"), text(body, "client_secret"), text(body, "status"));
    }

    /** GET /v1/payment_intents/{id}, with the latest charge expanded for the card's brand and last four. */
    public JsonNode retrievePaymentIntent(String id) {
        return call("GET", "/v1/payment_intents/" + encode(id) + "?expand%5B%5D=latest_charge", null, null);
    }

    /** POST /v1/payment_intents/{id}/cancel. */
    public String cancelPaymentIntent(String id) {
        return text(call("POST", "/v1/payment_intents/" + encode(id) + "/cancel", Map.of(), null), "status");
    }

    private JsonNode call(String method, String path, Map<String, String> form, String idempotencyKey) {
        if (!props.isUsable()) throw new StripeException("Stripe is not configured");
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(props.getApiBase() + path))
                .timeout(Duration.ofMillis(props.getTimeoutMs()))
                .header("Authorization", "Bearer " + props.getSecretKey())
                .header("Accept", "application/json");
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        if ("POST".equals(method)) {
            request.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody(form == null ? Map.of() : form)));
        } else {
            request.GET();
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode body = response.body() == null || response.body().isBlank()
                    ? objectMapper.createObjectNode() : objectMapper.readTree(response.body());
            if (response.statusCode() >= 300) {
                String message = body.path("error").path("message").asText("Stripe returned HTTP " + response.statusCode());
                // The path only: an intent id is not secret, and nothing else of the request is logged.
                log.warn("[STRIPE] {} {} failed with HTTP {}", method, path.replaceAll("\\?.*", ""), response.statusCode());
                throw new StripeException(message);
            }
            return body;
        } catch (StripeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StripeException("Stripe call interrupted");
        } catch (Exception e) {
            throw new StripeException("Stripe could not be reached: " + e.getClass().getSimpleName());
        }
    }

    static String formBody(Map<String, String> form) {
        StringJoiner joiner = new StringJoiner("&");
        form.forEach((key, value) -> joiner.add(encode(key) + "=" + encode(value == null ? "" : value)));
        return joiner.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
