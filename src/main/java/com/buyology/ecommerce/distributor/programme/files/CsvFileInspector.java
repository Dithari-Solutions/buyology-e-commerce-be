package com.buyology.ecommerce.distributor.programme.files;

import com.buyology.ecommerce.distributor.common.DistributorException;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Whether an uploaded "CSV" really is UTF-8 text, decided from its bytes, never from the name or type the
 * browser sent. A spreadsheet saved as .xlsx (a ZIP), an old .xls, a PDF or a picture renamed .csv is refused
 * before anything parses it, and so is text in another encoding (Excel's plain "CSV" is Windows-1252: save as
 * "CSV UTF-8" instead), so names with accents never arrive garbled.
 */
public final class CsvFileInspector {

    public static final long MAX_BYTES = 5L * 1024 * 1024;

    private CsvFileInspector() {
    }

    /** The file's text, without a UTF-8 byte order mark. */
    public static String text(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw DistributorException.badRequest("document_type", "The file is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw DistributorException.badRequest("document_size", "A sell-out CSV must be 5 MB or smaller");
        }
        if (looksBinary(bytes)) {
            throw DistributorException.badRequest("document_type",
                    "Upload a CSV file (in Excel: Save As, \"CSV UTF-8 (comma delimited)\")");
        }
        int offset = startsWith(bytes, 0xEF, 0xBB, 0xBF) ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            throw DistributorException.badRequest("csv_invalid", "Save the file as CSV UTF-8 and upload it again")
                    .with("problem", "encoding");
        }
    }

    static boolean looksBinary(byte[] h) {
        if (startsWith(h, 0x25, 0x50, 0x44, 0x46)) return true;            // %PDF
        if (startsWith(h, 0x50, 0x4B, 0x03, 0x04)) return true;            // ZIP: .xlsx, .numbers, .ods
        if (startsWith(h, 0xD0, 0xCF, 0x11, 0xE0)) return true;            // OLE: .xls
        if (startsWith(h, 0x89, 0x50, 0x4E, 0x47)) return true;            // PNG
        if (startsWith(h, 0xFF, 0xD8, 0xFF)) return true;                  // JPEG
        if (startsWith(h, 0x47, 0x49, 0x46, 0x38)) return true;            // GIF
        if (startsWith(h, 0xFF, 0xFE) || startsWith(h, 0xFE, 0xFF)) return true;   // UTF-16 text is not accepted
        int limit = Math.min(h.length, 64 * 1024);
        for (int i = 0; i < limit; i++) {
            if (h[i] == 0) return true;                                     // NUL never appears in CSV text
        }
        return false;
    }

    private static boolean startsWith(byte[] h, int... signature) {
        if (h.length < signature.length) return false;
        for (int i = 0; i < signature.length; i++) {
            if ((h[i] & 0xFF) != signature[i]) return false;
        }
        return true;
    }
}
