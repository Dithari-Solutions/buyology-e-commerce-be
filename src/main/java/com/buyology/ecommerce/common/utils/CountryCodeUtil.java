package com.buyology.ecommerce.common.utils;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class CountryCodeUtil {

    private CountryCodeUtil() {}

    private static final Map<String, Set<String>> EQUIVALENTS = Map.ofEntries(
            Map.entry("AZ", Set.of("AZ", "AZE")),
            Map.entry("AZE", Set.of("AZ", "AZE")),
            Map.entry("AE", Set.of("AE", "UAE", "ARE")),
            Map.entry("UAE", Set.of("AE", "UAE", "ARE")),
            Map.entry("ARE", Set.of("AE", "UAE", "ARE")),
            Map.entry("SA", Set.of("SA", "SAU")),
            Map.entry("SAU", Set.of("SA", "SAU")),
            // Store branches record alpha-2 and carts the catalogue's alpha-3, so a served market
            // missing here cannot match its own pickup branches or delivery addresses.
            Map.entry("IN", Set.of("IN", "IND")),
            Map.entry("IND", Set.of("IN", "IND")),
            Map.entry("BH", Set.of("BH", "BHR")),
            Map.entry("BHR", Set.of("BH", "BHR")),
            Map.entry("QA", Set.of("QA", "QAT")),
            Map.entry("QAT", Set.of("QA", "QAT")),
            Map.entry("OM", Set.of("OM", "OMN")),
            Map.entry("OMN", Set.of("OM", "OMN")),
            Map.entry("TR", Set.of("TR", "TUR")),
            Map.entry("TUR", Set.of("TR", "TUR")),
            Map.entry("EG", Set.of("EG", "EGY")),
            Map.entry("EGY", Set.of("EG", "EGY"))
    );

    public static boolean isSameCountry(String code1, String code2) {
        if (code1 == null || code2 == null) return false;
        String c1 = code1.trim().toUpperCase();
        String c2 = code2.trim().toUpperCase();
        if (c1.equals(c2)) return true;
        Set<String> eq = EQUIVALENTS.get(c1);
        return eq != null && eq.contains(c2);
    }

    /**
     * The code the {@code countries} table keys a market by: ISO alpha-3, except the platform's
     * historical "UAE" for the Emirates. Catalogue lookups match that code exactly, so an alpha-2
     * ("IN") would find no country and fall back to unscoped, cross-market prices. Blank stays
     * null; anything that is not a known alpha-2 is returned upper-cased as it came.
     */
    public static String catalogCode(String code) {
        if (code == null || code.isBlank()) return null;
        String c = code.trim().toUpperCase(Locale.ROOT);
        if (c.length() != 2) return c;
        if (c.equals("AE")) return "UAE";
        try {
            return new Locale("", c).getISO3Country();
        } catch (java.util.MissingResourceException e) {
            return c;
        }
    }
}
