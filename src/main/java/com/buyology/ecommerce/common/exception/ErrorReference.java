package com.buyology.ecommerce.common.exception;

import java.util.Locale;
import java.util.UUID;

/**
 * A short id that ties a generic message a client sees to the detail in the log.
 *
 * <p>Third-party error text stays out of API responses, and this is what lets support still find
 * it: the customer quotes the reference, and the log line carrying the same one has the reason.
 */
public final class ErrorReference {

    private ErrorReference() {
    }

    public static String next() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }
}
