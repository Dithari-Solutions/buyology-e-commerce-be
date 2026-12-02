package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.infrastructure.config.SecurityConfig;
import com.buyology.ecommerce.payment.config.PaymobProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Decides where Paymob sends a customer once they have paid.
 *
 * <p>That page receives Paymob's signed parameters, and the URL arrives from the client, so a crafted
 * checkout link could land a paying customer on someone else's site. Only our own origins are
 * honoured; anything else falls back to {@code paymob.redirection-url} rather than failing, because a
 * shopper who has paid must always get a return page.
 *
 * <p>The allowlist is the API's CORS list and not a second list of hosts. A browser can only start a
 * payment from an origin on it, so every storefront and region is there already, and opening a market
 * cannot leave a return page forgotten. The mobile app needs no entry: Paymob refuses a custom app
 * scheme, so it returns through {@code https://buyology.online}, which is built into that list.
 */
@Component
public class PaymentRedirectPolicy {

    private static final Logger log = LoggerFactory.getLogger(PaymentRedirectPolicy.class);

    private final PaymobProperties paymobProperties;
    private final Set<String> allowedOrigins;

    public PaymentRedirectPolicy(PaymobProperties paymobProperties,
                                 @Value("${app.cors.allowed-origins:http://localhost:3000,http://localhost:5173,http://localhost:8080}") String corsOrigins,
                                 @Value("${app.web-base-url:https://buyology.online}") String webBaseUrl) {
        this.paymobProperties = paymobProperties;
        Set<String> origins = new HashSet<>();
        SecurityConfig.resolveAllowedOrigins(corsOrigins).forEach(origin -> add(origins, origin));
        add(origins, webBaseUrl);
        add(origins, paymobProperties.getRedirectionUrl());
        this.allowedOrigins = Set.copyOf(origins);
    }

    private static void add(Set<String> origins, String url) {
        String origin = originOf(url);
        if (origin != null) origins.add(origin);
    }

    /** The URL to give Paymob: the client's when it is one of ours, otherwise the configured page. */
    public String resolve(String requested) {
        if (requested == null || requested.isBlank()) {
            return paymobProperties.getRedirectionUrl();
        }
        String origin = originOf(requested);
        if (origin != null && allowedOrigins.contains(origin)) {
            return requested;
        }
        log.warn("[PAYMENT] Ignored a return URL outside our own sites (origin {})",
                origin == null ? "unreadable" : origin.substring(0, Math.min(origin.length(), 100)));
        return paymobProperties.getRedirectionUrl();
    }

    /**
     * Scheme, host and any non-default port, or null when the URL has no such thing.
     *
     * <p>Parsed rather than matched as text: the look-alikes are all valid strings, such as a host in
     * the user-info part or ours as a prefix of someone else's.
     */
    static String originOf(String url) {
        if (url == null) return null;
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (uri.getHost() == null || uri.getRawUserInfo() != null
                    || !(scheme.equals("https") || scheme.equals("http"))) {
                return null;
            }
            int port = uri.getPort();
            boolean defaultPort = port == -1 || port == (scheme.equals("https") ? 443 : 80);
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
