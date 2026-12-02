package com.buyology.ecommerce.distributor.payment.service;

import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * The reference a distributor writes in the transfer description: the invoice number for one invoice, a
 * PAY- batch reference for several. The same function as the dashboard's {@code paymentReferenceFor}
 * (FNV-1a, Crockford base32), so the bank details page, the form and the receipt agree.
 */
public final class PaymentReference {

    private static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    private PaymentReference() {
    }

    public static String forInvoices(Collection<String> invoiceNumbers) {
        List<String> ids = new TreeSet<>(invoiceNumbers).stream().toList();
        if (ids.isEmpty()) return "";
        if (ids.size() == 1) return ids.get(0);
        String key = String.join("|", ids);
        return "PAY-" + base32(fnv1a(key, 0x811c9dc5L), 4) + base32(fnv1a(key, 0x01000193L), 4);
    }

    /** 32-bit FNV-1a over UTF-16 code units, as JavaScript's charCodeAt sees the string. */
    static long fnv1a(String text, long seed) {
        long hash = seed & 0xFFFFFFFFL;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash = (hash * 0x01000193L) & 0xFFFFFFFFL;
        }
        return hash;
    }

    static String base32(long value, int length) {
        StringBuilder out = new StringBuilder();
        long rest = value;
        for (int i = 0; i < length; i++) {
            out.append(CROCKFORD.charAt((int) (rest % 32)));
            rest = rest / 32;
        }
        return out.toString();
    }

    /** For duplicate checks: case, spaces, dashes and slashes do not matter. */
    public static String normalizeBankReference(String reference) {
        return reference == null ? "" : reference.toUpperCase().replaceAll("[\\s\\-/]", "");
    }
}
