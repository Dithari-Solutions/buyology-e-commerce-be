package com.buyology.ecommerce.distributor.programme;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;

/**
 * ISO 3166-1 alpha-2 country codes, as the dashboard shows territories, resellers and leads ("AE", "OM").
 * The platform's own countries table keys markets by alpha-3 (and "UAE" for the Emirates); {@link #alpha2Of}
 * turns either into alpha-2.
 */
public final class Territory {

    private static final Set<String> ALPHA2 = Set.of(Locale.getISOCountries());
    private static final Map<String, String> FROM_ALPHA3 = new HashMap<>();

    static {
        for (String code : ALPHA2) {
            try {
                FROM_ALPHA3.put(new Locale("", code).getISO3Country(), code);
            } catch (MissingResourceException ignored) {
                // a code without an alpha-3 form cannot be looked up that way
            }
        }
        FROM_ALPHA3.put("UAE", "AE");
    }

    private Territory() {
    }

    /** The upper-case alpha-2 code, or null when the value is not one. */
    public static String alpha2(String value) {
        if (value == null) return null;
        String code = value.trim().toUpperCase(Locale.ROOT);
        return code.length() == 2 && ALPHA2.contains(code) ? code : null;
    }

    /** Alpha-2 for an alpha-2, alpha-3 or the platform's "UAE"; null when unknown. */
    public static String alpha2Of(String code) {
        if (code == null || code.isBlank()) return null;
        String c = code.trim().toUpperCase(Locale.ROOT);
        if (c.length() == 2) return alpha2(c);
        return FROM_ALPHA3.get(c);
    }
}
