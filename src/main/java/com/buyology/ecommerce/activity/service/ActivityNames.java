package com.buyology.ecommerce.activity.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Names for the activity history's labels and values, in English where there is one: a product's
 * title, a brand's and a category's name. Read in the caller's transaction; never throws.
 */
@Component
public class ActivityNames {

    private static final String ENGLISH_FIRST =
            " ORDER BY CASE upper(language) WHEN 'EN' THEN 0 WHEN 'AZ' THEN 1 ELSE 2 END LIMIT 1";

    private final JdbcTemplate jdbc;

    public ActivityNames(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String productTitle(UUID productId) {
        return one("SELECT title FROM product_translations WHERE product_id = ?" + ENGLISH_FIRST, productId);
    }

    public String brandName(UUID brandId) {
        return one("SELECT name FROM brand_translations WHERE brand_id = ?" + ENGLISH_FIRST, brandId);
    }

    public String categoryName(UUID categoryId) {
        return one("SELECT name FROM product_category_translations WHERE category_id = ?" + ENGLISH_FIRST, categoryId);
    }

    /** A product's specifications as one line, only to tell whether an edit changed them. */
    public String productSpecs(UUID productId) {
        return one("SELECT string_agg(g.code || '=' || o.value || coalesce(o.unit, ''), ',' ORDER BY g.code, o.value, o.unit)"
                + " FROM product_spec_groups g JOIN product_spec_options o ON o.group_id = g.id WHERE g.product_id = ?", productId);
    }

    public String storeName(UUID storeId) {
        return one("SELECT name FROM stores WHERE id = ?", storeId);
    }

    /** A staff member as people know them: their name, else their email. */
    public String personName(UUID userId) {
        String name = one("SELECT trim(concat_ws(' ', first_name, last_name)) FROM users WHERE id = ?", userId);
        if (name != null) return name;
        return one("SELECT email FROM auth_credentials WHERE user_id = ? AND email IS NOT NULL ORDER BY email LIMIT 1", userId);
    }

    private String one(String sql, UUID id) {
        if (id == null) return null;
        try {
            List<String> rows = jdbc.queryForList(sql, String.class, id);
            return rows.stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
}
