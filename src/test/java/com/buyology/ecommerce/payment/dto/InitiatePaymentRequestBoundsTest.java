package com.buyology.ecommerce.payment.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two amounts a client can put on POST /api/payments/initiate.
 *
 * <p>CurrencyExchangeService refuses an absurd amount, but it is not the first thing to touch these:
 * PaymentService subtracts the order total from {@code amount} and writes {@code shippingFee} out
 * with toPlainString(). Either one expands "1e500000000" to half a billion digits, so they have to be
 * stopped at the request.
 */
class InitiatePaymentRequestBoundsTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static boolean accepted(String field, String value) {
        return VALIDATOR.validateValue(InitiatePaymentRequest.class, field, new BigDecimal(value)).isEmpty();
    }

    @Test
    void refusesExponentsThatExpandToBillionsOfDigits() {
        for (String field : List.of("amount", "shippingFee")) {
            for (String value : List.of("1e500000000", "1e14")) {
                assertThat(accepted(field, value)).as("%s=%s", field, value).isFalse();
            }
        }
        assertThat(accepted("shippingFee", "1e-500000000")).isFalse();
        assertThat(accepted("shippingFee", "-1e500000000")).isFalse();
    }

    @Test
    void keepsAcceptingWhatRealCheckoutsSend() {
        for (String value : List.of("0.01", "150.00", "59.97000000000001", "1E+3", "999999999999.99")) {
            assertThat(accepted("amount", value)).as(value).isTrue();
            assertThat(accepted("shippingFee", value)).as(value).isTrue();
        }
        assertThat(accepted("shippingFee", "0")).isTrue();
    }
}
