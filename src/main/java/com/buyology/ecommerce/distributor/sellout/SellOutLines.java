package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.sellout.SellOutDtos.DraftLine;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineProblem;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineView;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The line rules of the dashboard's {@code sell-out/validation.ts}, run again on the server: every line needs a
 * known SKU and whole, non-negative unit counts; a SKU may appear once per reseller (and once for other customers);
 * stock on hand is per SKU, so it is entered on one of that SKU's lines only.
 */
public final class SellOutLines {

    public static final int MAX_UNITS = 1_000_000;
    public static final int MAX_LINES = 1000;

    private static final Pattern WHOLE = Pattern.compile("^\\+?\\d+$");
    private static final Pattern NEGATIVE = Pattern.compile("^-\\s*(\\d+(\\.\\d*)?|\\.\\d+)$");
    private static final Pattern FRACTION = Pattern.compile("^\\+?(\\d+\\.\\d*|\\.\\d+)$");
    private static final BigInteger MAX = BigInteger.valueOf(MAX_UNITS);

    private SellOutLines() {
    }

    /** A count, or the problem code why the text is not one. */
    public record Count(Integer value, String code) {}

    /** The cleaned lines (only safe to use without problems), the problems, and whether nothing was filled in. */
    public record Check(List<LineView> lines, List<LineProblem> problems, boolean empty) {}

    public static Count parseCount(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) return new Count(null, "required");
        if (WHOLE.matcher(text).matches()) {
            BigInteger value = new BigInteger(text.startsWith("+") ? text.substring(1) : text);
            return value.compareTo(MAX) > 0 ? new Count(null, "too_large") : new Count(value.intValue(), null);
        }
        if (NEGATIVE.matcher(text).matches()) return new Count(null, "negative");
        if (FRACTION.matcher(text).matches()) return new Count(null, "not_whole");
        return new Count(null, "not_number");
    }

    public static boolean isBlank(DraftLine line) {
        return blank(line.sku()) && blank(line.unitsSold()) && blank(line.unitsOnHand()) && blank(line.resellerId())
                && blank(line.resellerInput());
    }

    /**
     * @param canonicalSku the catalog spelling of a SKU text, or null when unknown
     * @param resellerIds  the company's reseller ids
     */
    public static Check check(List<DraftLine> lines, Function<String, String> canonicalSku, Set<String> resellerIds) {
        List<LineProblem> problems = new ArrayList<>();
        List<LineView> clean = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, Integer> stockLine = new HashMap<>();
        for (int index = 0; index < lines.size(); index++) {
            DraftLine line = lines.get(index);
            if (line == null || isBlank(line)) continue;
            final int at = index;
            String rawSku = line.sku() == null ? "" : line.sku().trim();
            String sku = rawSku.isEmpty() ? null : canonicalSku.apply(rawSku);
            if (rawSku.isEmpty()) problems.add(new LineProblem(at, "sku", "required", null));
            else if (sku == null) problems.add(new LineProblem(at, "sku", "unknown_sku", rawSku));

            Count sold = parseCount(line.unitsSold());
            if (sold.code() != null) problems.add(new LineProblem(at, "unitsSold", sold.code(), null));
            Count onHand = parseCount(line.unitsOnHand());
            if (onHand.code() != null) problems.add(new LineProblem(at, "unitsOnHand", onHand.code(), null));

            String resellerId = null;
            String pending = line.resellerInput() == null ? "" : line.resellerInput().trim();
            String given = line.resellerId() == null ? "" : line.resellerId().trim();
            if (!given.isEmpty()) {
                if (resellerIds.contains(given)) resellerId = given;
                else problems.add(new LineProblem(at, "reseller", "unknown_reseller", given));
            } else if (!pending.isEmpty()) {
                problems.add(new LineProblem(at, "reseller", "unknown_reseller", pending));
            }

            if (sku != null) {
                String key = sku + "|" + (resellerId == null ? "" : resellerId);
                boolean duplicate = !seen.add(key);
                if (duplicate) problems.add(new LineProblem(at, "sku", "duplicate", sku));
                if (!duplicate && onHand.value() != null && onHand.value() > 0) {
                    if (stockLine.containsKey(sku)) problems.add(new LineProblem(at, "unitsOnHand", "on_hand_repeated", sku));
                    else stockLine.put(sku, at);
                }
            }
            clean.add(new LineView(sku != null ? sku : rawSku.toUpperCase(java.util.Locale.ROOT),
                    sold.value() == null ? 0 : sold.value(), onHand.value() == null ? 0 : onHand.value(),
                    resellerId == null ? null : UUID.fromString(resellerId)));
        }
        return new Check(clean, problems, clean.isEmpty());
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
