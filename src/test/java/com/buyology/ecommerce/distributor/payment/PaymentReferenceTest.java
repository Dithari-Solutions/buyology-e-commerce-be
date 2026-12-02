package com.buyology.ecommerce.distributor.payment;

import com.buyology.ecommerce.distributor.payment.service.PaymentReference;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The transfer reference must match the dashboard's paymentReferenceFor exactly, or the bank details
 * page and the receipt disagree. Expected values computed with the dashboard's own function (Node).
 */
class PaymentReferenceTest {

    @Test
    void oneInvoiceIsItsNumber() {
        assertThat(PaymentReference.forInvoices(List.of("INV-261129-0042"))).isEqualTo("INV-261129-0042");
        assertThat(PaymentReference.forInvoices(List.of())).isEmpty();
    }

    @Test
    void severalInvoicesMatchTheDashboard() {
        assertThat(PaymentReference.forInvoices(List.of("INV-261129-0002", "INV-261101-0001"))).isEqualTo("PAY-4JK6EJGN");
        assertThat(PaymentReference.forInvoices(List.of("INV-261129-0042", "INV-261130-0043", "INV-261201-0100")))
                .isEqualTo("PAY-MPRETQ8J");
        // Order and repeats do not matter.
        assertThat(PaymentReference.forInvoices(List.of("INV-261101-0001", "INV-261129-0002", "INV-261101-0001")))
                .isEqualTo("PAY-4JK6EJGN");
    }

    @Test
    void bankReferencesCompareWithoutPunctuation() {
        assertThat(PaymentReference.normalizeBankReference("utr 1234-56/78")).isEqualTo("UTR12345678");
    }
}
