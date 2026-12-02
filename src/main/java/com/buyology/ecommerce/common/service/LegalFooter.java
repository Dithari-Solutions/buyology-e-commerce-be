package com.buyology.ecommerce.common.service;

/**
 * The company line in every email footer: {@code app.legal-name} (LEGAL_NAME) and
 * {@code app.legal-address} (LEGAL_ADDRESS).
 *
 * <p>Until the owner sets them the footers read as they always have, "Dithari · United Arab Emirates":
 * a blank name is Dithari and a blank address is the country. Blank rather than unset matters, because
 * compose hands a variable the workflow does not define to the container as an empty string.
 *
 * <p>Templates carry {@code {{LEGAL_NAME}}} and {@code {{LEGAL_ADDRESS}}}; code-built emails use {@link #line}.
 * Both are HTML-escaped here, so a name such as "A &amp; B Trading" cannot break the markup.
 */
public final class LegalFooter {

    public static final String DEFAULT_NAME = "Dithari";

    /** What the footers showed before an address could be configured. */
    public static final String DEFAULT_LOCATION = "United Arab Emirates";

    private LegalFooter() {
    }

    /** The configured name on one line, or Dithari. */
    public static String name(String configured) {
        return oneLine(configured, DEFAULT_NAME);
    }

    /** The configured address on one line, or the country. */
    public static String address(String configured) {
        return oneLine(configured, DEFAULT_LOCATION);
    }

    /** "Name · Address", escaped for HTML. */
    public static String line(String configuredName, String configuredAddress) {
        return escape(name(configuredName)) + " · " + escape(address(configuredAddress));
    }

    /** Fills the two placeholders of a template, escaped for HTML. */
    public static String fill(String html, String configuredName, String configuredAddress) {
        return html.replace("{{LEGAL_NAME}}", escape(name(configuredName)))
                .replace("{{LEGAL_ADDRESS}}", escape(address(configuredAddress)));
    }

    /** Folds line breaks and runs of spaces: a footer line is one line. */
    private static String oneLine(String value, String fallback) {
        String folded = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        return folded.isEmpty() ? fallback : folded;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
