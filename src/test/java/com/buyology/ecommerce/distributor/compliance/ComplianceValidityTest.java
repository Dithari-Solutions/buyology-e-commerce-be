package com.buyology.ecommerce.distributor.compliance;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** documents/index.ts validity: approved, expiring within the warning window, or expired. */
class ComplianceValidityTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 29);

    @Test
    void theStateFollowsTheExpiryDate() {
        assertThat(ComplianceService.validity(TODAY.plusDays(31), TODAY, 30).state()).isEqualTo("approved");
        assertThat(ComplianceService.validity(TODAY.plusDays(30), TODAY, 30).state()).isEqualTo("expiring");
        assertThat(ComplianceService.validity(TODAY, TODAY, 30).state()).isEqualTo("expiring");
        ComplianceService.Validity expired = ComplianceService.validity(TODAY.minusDays(6), TODAY, 30);
        assertThat(expired.state()).isEqualTo("expired");
        assertThat(expired.days()).isEqualTo(-6);
        assertThat(ComplianceService.validity(null, TODAY, 30).days()).isNull();
    }
}
