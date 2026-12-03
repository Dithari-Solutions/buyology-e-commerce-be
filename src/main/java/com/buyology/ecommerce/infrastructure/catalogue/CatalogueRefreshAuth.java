package com.buyology.ecommerce.infrastructure.catalogue;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Recognises the background reloads a replica sends to itself.
 *
 * <p>A reload is an ordinary GET to this JVM's own port, so it runs exactly the code a visitor's
 * request runs, anonymously. What marks it is {@value #HEADER}, carrying a secret drawn at start-up
 * that never leaves the process, AND a loopback peer address read from the container's own socket.
 * The address is read beneath every request wrapper on purpose: ForwardedHeaderFilter rewrites
 * {@code getRemoteAddr()} from X-Forwarded-For, which a visitor controls.
 *
 * <p>What a forged reload would buy is small (it skips the rate limiter and forces one catalogue load),
 * but both checks are cheap, so both are made.
 */
public final class CatalogueRefreshAuth {

    public static final String HEADER = "X-Catalogue-Refresh";

    private final String token;

    public CatalogueRefreshAuth() {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        this.token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    /** The value to send in {@link #HEADER}. */
    public String token() {
        return token;
    }

    public boolean isInternalRefresh(HttpServletRequest request) {
        String presented = request.getHeader(HEADER);
        if (presented == null) return false;
        if (!MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        return isLoopback(socketPeer(request));
    }

    /** The peer address of the connection itself, beneath any wrapper that rewrites it. */
    static String socketPeer(ServletRequest request) {
        ServletRequest innermost = request;
        while (innermost instanceof ServletRequestWrapper wrapper) {
            innermost = wrapper.getRequest();
        }
        return innermost.getRemoteAddr();
    }

    static boolean isLoopback(String address) {
        if (address == null || address.isBlank()) return false;
        // Literal addresses only: InetAddress.getByName on a name would do a DNS lookup.
        if (!address.chars().allMatch(c -> Character.digit(c, 16) >= 0 || c == '.' || c == ':' || c == '%')) {
            return false;
        }
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
