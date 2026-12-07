package com.buyology.ecommerce.activity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The fields one change touched, as {@code [{field, from, to}]}. Only fields whose value really
 * changed are kept, so an edit that saved the same values records nothing.
 *
 * <p>A customer's own details (phone, address, email, recipient name) go in with {@link #touched}:
 * the field only, no values, so the history doesn't copy personal data into a second place.
 */
public final class ActivityChanges {

    /** Longest value kept; the dashboard cuts at 120 characters anyway. */
    static final int MAX_VALUE = 300;
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Change(String field, String from, String to) {
    }

    private final List<Change> changes = new ArrayList<>();

    public static ActivityChanges of() {
        return new ActivityChanges();
    }

    /** One field's value before and after; left out when they read the same. */
    public ActivityChanges change(String field, Object from, Object to) {
        String a = text(from);
        String b = text(to);
        if (!Objects.equals(a, b)) changes.add(new Change(field, a, b));
        return this;
    }

    /** A field whose new value is all there is to say: a courier assigned, an amount collected. */
    public ActivityChanges set(String field, Object to) {
        String b = text(to);
        if (b != null) changes.add(new Change(field, null, b));
        return this;
    }

    /** A field that changed when its values must not be kept (a customer's phone or address). */
    public ActivityChanges touched(String field, Object from, Object to) {
        if (!Objects.equals(text(from), text(to))) changes.add(new Change(field, null, null));
        return this;
    }

    /** Adds another list's changes after these. */
    public ActivityChanges addAll(ActivityChanges other) {
        if (other != null) changes.addAll(other.changes);
        return this;
    }

    /** "1050 AED": an amount with its currency, for {@link #set}. */
    public static String amount(BigDecimal value, String currency) {
        String v = text(value);
        if (v == null) return null;
        return currency == null || currency.isBlank() ? v : v + " " + currency.strip();
    }

    public boolean isEmpty() {
        return changes.isEmpty();
    }

    public List<Change> list() {
        return List.copyOf(changes);
    }

    /** The JSON the changes column keeps; null when nothing changed. */
    public String toJson() {
        if (changes.isEmpty()) return null;
        List<Map<String, String>> out = new ArrayList<>();
        for (Change c : changes) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("field", c.field());
            if (c.from() != null) m.put("from", c.from());
            if (c.to() != null) m.put("to", c.to());
            out.add(m);
        }
        try {
            return JSON.writeValueAsString(out);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /** 1050.00 → "1050", 999.5 → "999.50": whole amounts plain, others to the fils. */
    private static String money(BigDecimal d) {
        BigDecimal plain = d.stripTrailingZeros();
        if (plain.scale() <= 0) return plain.setScale(0).toPlainString();
        return d.setScale(Math.max(2, plain.scale()), java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /** A value as text: enums by name, amounts as {@link #money}, long text cut. */
    static String text(Object v) {
        if (v == null) return null;
        String s;
        if (v instanceof Enum<?> e) s = e.name();
        else if (v instanceof BigDecimal d) s = money(d);
        else s = String.valueOf(v);
        s = s.strip();
        if (s.isEmpty()) return null;
        return s.length() > MAX_VALUE ? s.substring(0, MAX_VALUE - 1) + "…" : s;
    }
}
