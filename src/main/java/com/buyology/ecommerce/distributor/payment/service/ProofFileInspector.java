package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.distributor.common.DistributorException;

/**
 * What an uploaded proof really is, decided from its first bytes: PDF, PNG or JPEG, at most 10 MB.
 * The name and type the browser sent are never trusted, so "invoice.pdf" that is really HTML is refused,
 * and the file is stored under a generated name with the type found here.
 */
public final class ProofFileInspector {

    public static final long MAX_BYTES = 10L * 1024 * 1024;

    public record Kind(String contentType, String extension) {}

    public static final Kind PDF = new Kind("application/pdf", "pdf");
    public static final Kind PNG = new Kind("image/png", "png");
    public static final Kind JPEG = new Kind("image/jpeg", "jpg");

    private ProofFileInspector() {
    }

    /** The kind of a file, or {@code document_type} / {@code document_size} refusals. */
    public static Kind inspect(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw DistributorException.badRequest("document_type", "The file is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw DistributorException.badRequest("document_size", "Each proof must be 10 MB or smaller");
        }
        Kind kind = sniff(bytes);
        if (kind == null) {
            throw DistributorException.badRequest("document_type", "Upload a PDF, PNG or JPEG file");
        }
        return kind;
    }

    static Kind sniff(byte[] h) {
        // "%PDF-": a PDF may carry a few bytes of junk first, which readers tolerate up to 1 KB.
        if (indexOf(h, new byte[]{0x25, 0x50, 0x44, 0x46, 0x2D}, 1024) >= 0) return PDF;
        if (startsWith(h, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return PNG;
        if (startsWith(h, 0xFF, 0xD8, 0xFF)) return JPEG;
        return null;
    }

    private static boolean startsWith(byte[] h, int... signature) {
        if (h.length < signature.length) return false;
        for (int i = 0; i < signature.length; i++) {
            if ((h[i] & 0xFF) != signature[i]) return false;
        }
        return true;
    }

    private static int indexOf(byte[] h, byte[] needle, int within) {
        int limit = Math.min(h.length - needle.length, within);
        outer:
        for (int i = 0; i <= limit; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (h[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** A display name: no path, no control characters, at most 200 characters. */
    public static String displayName(String original, Kind kind) {
        String name = original == null ? "" : original;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\p{Cntrl}\"<>]", "").trim();
        if (name.isEmpty()) name = "proof." + kind.extension();
        return name.length() <= 200 ? name : name.substring(name.length() - 200);
    }
}
