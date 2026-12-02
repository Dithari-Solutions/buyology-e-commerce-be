package com.buyology.ecommerce.common.utils;

import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;

/**
 * Cleans user-generated free text (chat messages, reviews, questions, ratings, supplier/product
 * copy) on the write path. These fields are plain text, never rich HTML, so we strip ALL markup
 * and keep the decoded plain-text content.
 *
 * <p>The result is plain text, not safe HTML. Decoding is the last step, so a payload that arrives
 * encoded comes out live: {@code &lt;b&gt;} is stored as {@code <b>}. That is what keeps "Tom &amp;
 * Jerry" readable everywhere, and it means this is no substitute for escaping: anything rendering
 * this text as HTML must escape it at that point, as {@code EmailService} does.
 */
public final class HtmlSanitizer {

    private HtmlSanitizer() {
    }

    /**
     * Removes every HTML tag/attribute and returns the plain-text content with entities
     * decoded back to their literal characters, which can include angle brackets. Null-safe;
     * preserves leading/trailing whitespace semantics of the caller (does not trim).
     */
    public static String stripHtml(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        // Safelist.none() drops all tags; Jsoup escapes the surviving text, so decode it
        // back to plain text (e.g. "Tom &amp; Jerry" -> "Tom & Jerry").
        String cleaned = Jsoup.clean(input, Safelist.none());
        return Parser.unescapeEntities(cleaned, false);
    }
}
