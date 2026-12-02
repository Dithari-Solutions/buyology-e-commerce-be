package com.buyology.ecommerce.distributor.programme;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The small JSON values the programme keeps in TEXT columns (contact lists, territory codes, category amounts,
 * sell-out drafts). Written and read only by this code, so a value that does not parse is treated as empty
 * rather than failing the page that shows it.
 */
public final class ProgrammeJson {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);

    private ProgrammeJson() {
    }

    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write JSON", e);
        }
    }

    public static <T> T read(String json, TypeReference<T> type, T fallback) {
        if (json == null || json.isBlank()) return fallback;
        try {
            T value = MAPPER.readValue(json, type);
            return value == null ? fallback : value;
        } catch (JsonProcessingException e) {
            return fallback;
        }
    }

    public static List<String> strings(String json) {
        return read(json, new TypeReference<List<String>>() {}, new ArrayList<>());
    }

    /** A {"key": amount} map, in the order it was written. */
    public static Map<String, BigDecimal> amounts(String json) {
        return read(json, new TypeReference<LinkedHashMap<String, BigDecimal>>() {}, new LinkedHashMap<>());
    }

    public static Map<String, String> stringMap(String json) {
        return read(json, new TypeReference<LinkedHashMap<String, String>>() {}, new LinkedHashMap<>());
    }
}
