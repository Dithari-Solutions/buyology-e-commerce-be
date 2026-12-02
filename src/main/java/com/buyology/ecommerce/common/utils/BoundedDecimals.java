package com.buyology.ecommerce.common.utils;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.NumberDeserializers;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.springframework.util.NumberUtils;
import org.springframework.util.StringUtils;

import java.beans.PropertyEditorSupport;
import java.io.IOException;
import java.math.BigDecimal;

/**
 * Keeps a number from a request from costing more than it looks like.
 *
 * <p>"1e500000000" is eleven characters and parses at once, because a BigDecimal holds only the
 * exponent. The bill comes at the first {@code setScale}, {@code add} or {@code divide}, which expand it
 * to half a billion digits on the request thread, and a handful of those pin every core. Guarding the
 * arithmetic means finding every place a request's number meets some, and a promo preview, a credit
 * payback and a payment each got there before any check did. So this sits where text becomes a
 * BigDecimal, once for every JSON body and every request parameter, and a new field cannot miss it.
 *
 * <p>Only the exponent is limited, and far outside anything real: the widest thing a client sends is a
 * JavaScript double, which stops at 1e308 and 5e-324, and inside this limit the arithmetic costs
 * microseconds. Limits that mean something for an amount stay where the amount is used.
 */
public final class BoundedDecimals {

    private static final int MAX_SCALE = 1_000;

    private BoundedDecimals() {
    }

    /**
     * For a number that arrives as plain text and is parsed by hand.
     *
     * @throws IllegalArgumentException if it is not a number, or is outside the limit
     */
    public static BigDecimal parse(String text) {
        BigDecimal value = NumberUtils.parseNumber(text, BigDecimal.class);
        if (!isWithinLimit(value)) {
            throw new IllegalArgumentException("That number is out of range.");
        }
        return value;
    }

    private static boolean isWithinLimit(BigDecimal value) {
        return Math.abs((long) value.scale()) <= MAX_SCALE;
    }

    /** Every JSON body: register this on the ObjectMapper that reads them. */
    public static SimpleModule jacksonModule() {
        return new SimpleModule("bounded-decimals").addDeserializer(BigDecimal.class, new JsonBound());
    }

    private static final class JsonBound extends NumberDeserializers.BigDecimalDeserializer {
        @Override
        public BigDecimal deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            BigDecimal value = super.deserialize(parser, context);
            if (value != null && !isWithinLimit(value)) {
                throw context.weirdNumberException(value, BigDecimal.class, "out of range");
            }
            return value;
        }
    }

    /**
     * Every request parameter, through {@code BoundedDecimalBinding}.
     *
     * <p>An editor rather than a Converter on purpose: a Converter that refuses is not the end of it,
     * because Spring falls back to its default number editor, which then parses the value anyway.
     */
    public static final class ParameterEditor extends PropertyEditorSupport {
        @Override
        public void setAsText(String text) {
            setValue(StringUtils.hasText(text) ? parse(text) : null);
        }
    }
}
