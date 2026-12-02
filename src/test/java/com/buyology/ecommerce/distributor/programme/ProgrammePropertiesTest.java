package com.buyology.ecommerce.distributor.programme;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** The owner-decision settings parse as documented, and a bad value falls back instead of breaking the programme. */
class ProgrammePropertiesTest {

    @Test
    void rebateTiersAreSortedAndBadOnesFallBack() {
        ProgrammeProperties props = new ProgrammeProperties();
        props.setRebateTiers("120:3, 90:1.5 ,100:2");
        assertThat(props.rebateTierList()).extracting(t -> t.fromPercent().toPlainString() + ":" + t.ratePercent().toPlainString())
                .containsExactly("90:1.5", "100:2", "120:3");
        props.setRebateTiers("ninety:one");
        assertThat(props.rebateTierList()).hasSize(3);
        props.setRebateTiers("90:150");
        assertThat(props.rebateTierList().get(0).ratePercent()).isEqualByComparingTo("1");
    }

    @Test
    void supportHoursFillMissingPrioritiesWithTheDefaults() {
        ProgrammeProperties props = new ProgrammeProperties();
        props.setSupportResponseHours("urgent:2, low:72, bogus:1");
        assertThat(props.supportHours()).containsEntry(ProgrammeProperties.Priority.URGENT, 2)
                .containsEntry(ProgrammeProperties.Priority.LOW, 72)
                .containsEntry(ProgrammeProperties.Priority.HIGH, 8)
                .containsEntry(ProgrammeProperties.Priority.NORMAL, 24);
    }

    @Test
    void resellerDiscountsNeedThreeSaneValues() {
        ProgrammeProperties props = new ProgrammeProperties();
        assertThat(props.defaultResellerDiscounts()).containsExactly(new BigDecimal("5"), new BigDecimal("10"), new BigDecimal("15"));
        props.setResellerDiscounts("2.5,7,95");
        assertThat(props.defaultResellerDiscounts()).containsExactly(new BigDecimal("5"), new BigDecimal("10"), new BigDecimal("15"));
        props.setResellerDiscounts("2.5,7,12");
        assertThat(props.defaultResellerDiscounts()).containsExactly(new BigDecimal("2.5"), new BigDecimal("7"), new BigDecimal("12"));
    }

    @Test
    void theDueDayStaysInsideEveryMonth() {
        ProgrammeProperties props = new ProgrammeProperties();
        props.setSellOutDueDay(31);
        assertThat(props.safeSellOutDueDay()).isEqualTo(28);
        props.setSellOutDueDay(0);
        assertThat(props.safeSellOutDueDay()).isEqualTo(1);
    }
}
