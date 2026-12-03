package com.buyology.ecommerce.product.service;

import java.util.Locale;

/**
 * The admin product list's sort, validated and spelled the way
 * {@code ProductRepository.searchAdminSorted} expects it.
 *
 * <p>{@code key} is one of {@code createdAt | name | quantity | category}; {@code direction} is
 * {@code asc | desc}. Both arrive as free text from the query string, so anything else is refused with
 * an {@link IllegalArgumentException} (a 400) rather than silently ignored: a dashboard that asks for a
 * sort it does not get would show a list that looks sorted and is not.
 *
 * @param key       canonical sort key
 * @param direction {@code asc} or {@code desc}
 */
public record AdminProductSort(String key, String direction) {

    public static final String CREATED_AT = "createdAt";
    public static final String NAME = "name";
    public static final String QUANTITY = "quantity";
    public static final String CATEGORY = "category";

    public static final String ASC = "asc";
    public static final String DESC = "desc";

    /** Newest first — what the list has always done, and what a caller passing nothing still gets. */
    public static final AdminProductSort DEFAULT = new AdminProductSort(CREATED_AT, DESC);

    /**
     * Parses the {@code sort} and {@code dir} query parameters (case-insensitive, trimmed; blank means
     * absent). The default direction is {@code desc} for createdAt (newest first) and {@code asc} for
     * every other key (A to Z, lowest stock first).
     */
    public static AdminProductSort parse(String sort, String dir) {
        String key = canonicalKey(sort);
        String direction;
        if (dir == null || dir.isBlank()) {
            direction = CREATED_AT.equals(key) ? DESC : ASC;
        } else {
            direction = dir.trim().toLowerCase(Locale.ROOT);
            if (!ASC.equals(direction) && !DESC.equals(direction)) {
                throw new IllegalArgumentException(
                        "Unknown dir '" + dir.trim() + "'. Use one of: asc, desc");
            }
        }
        return new AdminProductSort(key, direction);
    }

    private static String canonicalKey(String sort) {
        if (sort == null || sort.isBlank()) {
            return CREATED_AT;
        }
        return switch (sort.trim().toLowerCase(Locale.ROOT)) {
            case "createdat" -> CREATED_AT;
            case "name" -> NAME;
            case "quantity" -> QUANTITY;
            case "category" -> CATEGORY;
            default -> throw new IllegalArgumentException(
                    "Unknown sort '" + sort.trim() + "'. Use one of: createdAt, name, quantity, category");
        };
    }
}
