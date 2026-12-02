package com.buyology.ecommerce.common.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The small JSON object an audit event keeps in its metadata column.
 *
 * <p>Role names, permission codes, account types and counts only: never an email, a phone number or
 * anything else a person typed. The monitor feed passes on these keys and no others.
 */
public final class AuditDetails {

    public static final String ROLE = "role";
    public static final String FROM = "from";
    public static final String TO = "to";
    public static final String PERMISSION = "permission";
    public static final String COUNT = "count";

    /** The keys the monitor feed lets through, in the order it writes them. */
    public static final List<String> KEYS = List.of(ROLE, FROM, TO, PERMISSION, COUNT);

    private static final ObjectMapper JSON = new ObjectMapper();

    private AuditDetails() {
    }

    /** Key and value pairs, in order. A null value is left out. */
    public static String of(Object... pairs) {
        Map<String, Object> details = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                details.put(String.valueOf(pairs[i]), pairs[i + 1]);
            }
        }
        try {
            return JSON.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    /** Names as one sorted, comma-separated value, so the same set always reads the same. */
    public static String names(Collection<String> names) {
        return names.stream().filter(Objects::nonNull).distinct().sorted().collect(Collectors.joining(","));
    }
}
