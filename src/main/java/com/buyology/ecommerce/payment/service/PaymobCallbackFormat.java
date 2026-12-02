package com.buyology.ecommerce.payment.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The strict shape of a callback's signed fields.
 *
 * <p>Paymob's HMAC joins its fields with no separator, so characters can move between neighbours and
 * the signature still verifies: {@code amount_cents} "5000" beside {@code created_at} "2026-11-03…"
 * reads the same as "50002026" beside "-11-03…". Each field having one exact form is what stops
 * that, because a moved character leaves one of the two malformed.
 *
 * <p>Values may be JSON types (the webhook) or strings (the browser redirect, rebuilt from a query
 * string). Checked on credit paybacks only, which is where a rewritten amount becomes money with
 * nothing else to catch it. An order's callback has to match the attempt it settles and Paymob's own
 * record, and a format no stored payload has confirmed should not stand between a customer and an
 * order they paid for.
 */
final class PaymobCallbackFormat {

    private static final Pattern WHOLE_NUMBER = Pattern.compile("[0-9]{1,18}");
    private static final Pattern CREATED_AT = Pattern.compile(
            "[0-9]{4}-[0-9]{2}-[0-9]{2}[T ][0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?(Z|[+-][0-9]{2}(:?[0-9]{2})?)?");
    private static final List<String> BOOLEANS = List.of(
            "error_occured", "has_parent_transaction", "is_3d_secure", "is_auth", "is_capture",
            "is_refunded", "is_standalone_payment", "is_voided", "pending", "success");

    private PaymobCallbackFormat() {
    }

    /**
     * @param expectedIntegrationId what this callback's integration must be; blank skips the check
     * @param expectedOwner         our merchant id at Paymob; blank skips the check
     * @return the first field that is wrong, or null when the callback is well-formed
     */
    static String problem(JsonNode obj, String expectedIntegrationId, String expectedOwner) {
        if (!isWholeNumber(obj.get("id"))) return "id";
        if (!isWholeNumber(obj.get("amount_cents"))) return "amount_cents";
        JsonNode createdAt = obj.get("created_at");
        if (createdAt == null || !createdAt.isTextual() || !CREATED_AT.matcher(createdAt.asText()).matches()) {
            return "created_at";
        }
        if (!isBoolean(obj.get("success"))) return "success";
        if (!isBoolean(obj.get("pending"))) return "pending";
        for (String field : BOOLEANS) {
            if (obj.has(field) && !isBoolean(obj.get(field))) return field;
        }
        if (!matches(obj.get("integration_id"), expectedIntegrationId)) return "integration_id";
        if (!matches(obj.get("owner"), expectedOwner)) return "owner";
        return null;
    }

    private static boolean isWholeNumber(JsonNode node) {
        if (node == null) return false;
        return node.isIntegralNumber() ? node.asLong() >= 0
                : node.isTextual() && WHOLE_NUMBER.matcher(node.asText()).matches();
    }

    private static boolean isBoolean(JsonNode node) {
        if (node == null) return false;
        return node.isBoolean() || (node.isTextual() && List.of("true", "false").contains(node.asText()));
    }

    private static boolean matches(JsonNode node, String expected) {
        if (expected == null || expected.isBlank()) return true;
        return isWholeNumber(node) && expected.trim().equals(node.asText());
    }
}
