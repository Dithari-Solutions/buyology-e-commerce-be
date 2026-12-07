package com.buyology.ecommerce.activity.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityChangesTest {

    @Test
    void keepsOnlyFieldsWhoseValueChanged() {
        ActivityChanges c = ActivityChanges.of()
                .change("status", "PAID", "PAID")
                .change("courier", null, "Ali")
                .change("price", new BigDecimal("1050.00"), new BigDecimal("1050"));
        assertThat(c.list()).containsExactly(new ActivityChanges.Change("courier", null, "Ali"));
    }

    @Test
    void touchedKeepsTheFieldButNotTheValues() {
        ActivityChanges c = ActivityChanges.of()
                .touched("phone", "+971 50 000 0000", "+971 50 111 1111")
                .touched("address", "same", "same");
        assertThat(c.list()).containsExactly(new ActivityChanges.Change("phone", null, null));
        assertThat(c.toJson()).isEqualTo("[{\"field\":\"phone\"}]").doesNotContain("971");
    }

    @Test
    void amountsReadAsPeopleWriteThem() {
        assertThat(ActivityChanges.amount(new BigDecimal("1050.00"), "AED")).isEqualTo("1050 AED");
        assertThat(ActivityChanges.amount(new BigDecimal("999.5"), "AED")).isEqualTo("999.50 AED");
        assertThat(ActivityChanges.amount(new BigDecimal("12.345"), null)).isEqualTo("12.345");
        assertThat(ActivityChanges.amount(null, "AED")).isNull();
    }

    @Test
    void enumsByNameAndLongTextCut() {
        assertThat(ActivityChanges.text(Thread.State.RUNNABLE)).isEqualTo("RUNNABLE");
        String cut = ActivityChanges.text("x".repeat(500));
        assertThat(cut).hasSize(ActivityChanges.MAX_VALUE).endsWith("…");
        assertThat(ActivityChanges.text("   ")).isNull();
    }

    @Test
    void nothingChangedIsNoJson() {
        assertThat(ActivityChanges.of().toJson()).isNull();
        assertThat(ActivityChanges.of().set("courier", " ").isEmpty()).isTrue();
    }

    @Test
    void addAllAppendsInOrder() {
        ActivityChanges c = ActivityChanges.of().set("variant", "SKU-1")
                .addAll(ActivityChanges.of().change("price", "10", "12"))
                .addAll(null);
        assertThat(c.list()).extracting(ActivityChanges.Change::field).containsExactly("variant", "price");
        assertThat(c.toJson()).isEqualTo(
                "[{\"field\":\"variant\",\"to\":\"SKU-1\"},{\"field\":\"price\",\"from\":\"10\",\"to\":\"12\"}]");
    }
}
