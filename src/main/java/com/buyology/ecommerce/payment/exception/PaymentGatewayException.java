package com.buyology.ecommerce.payment.exception;

/**
 * Thrown when a call to the external payment provider (Paymob) fails — network
 * error, non-2xx response, or an unexpected payload. Carrying a distinct type lets
 * {@code GlobalExceptionHandler} return a payment-specific 502 instead of the opaque
 * catch-all "An unexpected error occurred" (HTTP 500), which made gateway
 * misconfiguration impossible to diagnose.
 *
 * <p>The message can hold the gateway's raw reply, so it is for the log and for staff.
 * A shopper gets a generic message with a reference that finds it.
 */
public class PaymentGatewayException extends RuntimeException {

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, cause);
    }
}
