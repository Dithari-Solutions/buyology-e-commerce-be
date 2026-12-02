package com.buyology.ecommerce.distributor.mdf;

import com.buyology.ecommerce.distributor.mdf.MdfDtos.BalanceView;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The fund (mdf/index.ts computeMdfBalance): accrued on purchases, held by open requests, spent by paid claims. */
class MdfBalanceTest {

    private static MdfRequest request(MdfRequest.Status status, String amount, String approved, String claimed, int year) {
        MdfRequest r = new MdfRequest();
        r.setStatus(status);
        r.setAmount(new BigDecimal(amount));
        if (approved != null) r.setApprovedAmount(new BigDecimal(approved));
        if (claimed != null) r.setClaimActualAmount(new BigDecimal(claimed));
        r.setFundYear(year);
        return r;
    }

    @Test
    void submittedAndApprovedRequestsHoldTheFundAndPaidClaimsSpendIt() {
        List<MdfRequest> requests = List.of(
                request(MdfRequest.Status.DRAFT, "900", null, null, 2026),
                request(MdfRequest.Status.SUBMITTED, "300", null, null, 2026),
                request(MdfRequest.Status.PRE_APPROVED, "500", "400", null, 2026),
                request(MdfRequest.Status.CLAIM_SUBMITTED, "200", "200", "150", 2026),
                request(MdfRequest.Status.CLAIM_APPROVED, "250", "250", "240", 2026),
                request(MdfRequest.Status.DECLINED, "999", null, null, 2026),
                request(MdfRequest.Status.SUBMITTED, "777", null, null, 2025));
        BalanceView balance = MdfService.balance(2026, new BigDecimal("200000.00"), BigDecimal.ONE, requests, LocalDate.of(2026, 11, 29));
        assertThat(balance.accrued()).isEqualByComparingTo("2000.00");
        assertThat(balance.committed()).isEqualByComparingTo("900.00"); // 300 + 400 + 200
        assertThat(balance.claimed()).isEqualByComparingTo("240.00");
        assertThat(balance.available()).isEqualByComparingTo("860.00");
        assertThat(balance.expiresOn()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(balance.daysToExpiry()).isEqualTo(32);
    }

    @Test
    void theAvailableFundNeverGoesBelowZero() {
        BalanceView balance = MdfService.balance(2026, new BigDecimal("1000"), BigDecimal.ONE,
                List.of(request(MdfRequest.Status.SUBMITTED, "50", null, null, 2026)), LocalDate.of(2026, 3, 1));
        assertThat(balance.accrued()).isEqualByComparingTo("10.00");
        assertThat(balance.available()).isEqualByComparingTo("0.00");
    }
}
