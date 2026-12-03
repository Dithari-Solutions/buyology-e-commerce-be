package com.buyology.ecommerce.product.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The admin product list's sort parameters: defaults, spelling, and refusal of anything else. */
class AdminProductSortTest {

    @Test
    void nothingAskedForIsNewestFirst() {
        assertEquals(AdminProductSort.DEFAULT, AdminProductSort.parse(null, null));
        assertEquals(new AdminProductSort("createdAt", "desc"), AdminProductSort.parse("  ", ""));
    }

    @Test
    void createdAtDefaultsToDescendingAndEveryOtherKeyToAscending() {
        assertEquals("desc", AdminProductSort.parse("createdAt", null).direction());
        assertEquals("asc", AdminProductSort.parse("name", null).direction());
        assertEquals("asc", AdminProductSort.parse("quantity", null).direction());
        assertEquals("asc", AdminProductSort.parse("category", null).direction());
    }

    @Test
    void anExplicitDirectionWins() {
        assertEquals(new AdminProductSort("createdAt", "asc"), AdminProductSort.parse("createdAt", "asc"));
        assertEquals(new AdminProductSort("name", "desc"), AdminProductSort.parse("name", "desc"));
    }

    @Test
    void spellingIsForgivingAboutCaseAndSpaces() {
        assertEquals(new AdminProductSort("createdAt", "asc"), AdminProductSort.parse(" CREATEDAT ", " ASC "));
        assertEquals(new AdminProductSort("quantity", "desc"), AdminProductSort.parse("Quantity", "DESC"));
    }

    @Test
    void anUnknownSortIsRefusedWithTheAllowedValues() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AdminProductSort.parse("price", null));
        assertTrue(e.getMessage().contains("price"));
        assertTrue(e.getMessage().contains("createdAt, name, quantity, category"));
    }

    @Test
    void anUnknownDirectionIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AdminProductSort.parse("name", "up"));
        assertTrue(e.getMessage().contains("asc, desc"));
    }
}
