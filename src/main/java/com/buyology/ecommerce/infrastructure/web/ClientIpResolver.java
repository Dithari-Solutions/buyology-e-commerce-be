package com.buyology.ecommerce.infrastructure.web;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The client address a request should be counted against, and how far the forwarded headers are trusted.
 *
 * <p>Three settings, all off by default:
 * <ul>
 *   <li>{@code app.trust-forwarded-headers} (TRUST_FORWARDED_HEADERS): false = the TCP peer, which behind
 *       the proxy is the proxy itself, so every visitor shares one address. Safe, but coarse.</li>
 *   <li>{@code app.trusted-proxies} (TRUSTED_PROXIES): the proxies' own addresses or CIDR ranges, for
 *       example the conf server's WireGuard address. With a list, the headers are believed only on a
 *       request that arrived from one of these, and X-Forwarded-For is read from the right, skipping
 *       these hops, so a value the client typed at the left end is never taken.</li>
 *   <li>{@code app.client-ip-header} (CLIENT_IP_HEADER): one header the proxy SETS (overwrites) with the
 *       client address, such as CF-Connecting-IP or X-Real-IP. Preferred to X-Forwarded-For.</li>
 * </ul>
 *
 * <p>It used to take the LEFTMOST X-Forwarded-For value, which is the one the client controls, because
 * Cloudflare and nginx append to what they receive. Any caller could pick a fresh bucket per request.
 * Now, with trust on and no proxy list, the RIGHTMOST value is taken: the hop our own proxy added, which a
 * client cannot forge. That is per proxy-hop rather than per visitor until the proxy list or header is set.
 *
 * <p>The peer address is read from the innermost request: Spring's ForwardedHeaderFilter wraps the request
 * and answers {@code getRemoteAddr()} from X-Forwarded-For, so code that runs after it would otherwise see
 * the client's own claim.
 */
@Component
public class ClientIpResolver {

    private static final Logger log = LoggerFactory.getLogger(ClientIpResolver.class);

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private final boolean trustForwardedHeaders;
    private final List<Cidr> trustedProxies;
    private final String clientIpHeader;

    public ClientIpResolver(@Value("${app.trust-forwarded-headers:false}") boolean trustForwardedHeaders,
                            @Value("${app.trusted-proxies:}") String trustedProxiesCsv,
                            @Value("${app.client-ip-header:}") String clientIpHeader) {
        this.trustForwardedHeaders = trustForwardedHeaders;
        this.trustedProxies = parseProxies(trustedProxiesCsv);
        this.clientIpHeader = clientIpHeader == null ? "" : clientIpHeader.trim();
        if (trustForwardedHeaders && trustedProxies.isEmpty()) {
            log.warn("[CLIENT-IP] TRUST_FORWARDED_HEADERS is on with no TRUSTED_PROXIES: the headers are believed "
                    + "from any peer. Set TRUSTED_PROXIES to the proxy's address.");
        }
    }

    /** Off, as built when nothing is configured. */
    public static ClientIpResolver untrusting() {
        return new ClientIpResolver(false, "", "");
    }

    public boolean trustsForwardedHeaders() {
        return trustForwardedHeaders;
    }

    public String resolve(HttpServletRequest request) {
        String peer = peerAddress(request);
        if (!trustForwardedHeaders) {
            return peer;
        }
        if (!trustedProxies.isEmpty() && !isTrustedProxy(peer)) {
            // Not from our proxy, so whatever it says about its client is its own claim.
            return peer;
        }
        if (!clientIpHeader.isEmpty()) {
            String value = request.getHeader(clientIpHeader);
            String literal = value == null ? null : literal(value.trim());
            return literal != null ? literal : peer;
        }
        String xff = request.getHeader("X-Forwarded-For");
        if (xff == null || xff.isBlank()) {
            return peer;
        }
        List<String> hops = new ArrayList<>();
        for (String hop : xff.split(",")) {
            String literal = literal(hop.trim());
            if (literal == null) {
                // A hop that is not an address was typed, not appended by a proxy; nothing left of it counts.
                hops.clear();
                continue;
            }
            hops.add(literal);
        }
        // From the right: the last hop was added by the proxy that talked to us. Skip our own proxies.
        for (int i = hops.size() - 1; i >= 0; i--) {
            if (trustedProxies.isEmpty() || !isTrustedProxy(hops.get(i))) {
                return hops.get(i);
            }
        }
        return hops.isEmpty() ? peer : hops.get(0);
    }

    /** The TCP peer of the innermost request, before any wrapper re-read it from a header. */
    public static String peerAddress(ServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) {
            current = wrapper.getRequest();
        }
        return current.getRemoteAddr();
    }

    boolean isTrustedProxy(String address) {
        byte[] bytes = bytesOf(address);
        if (bytes == null) {
            return false;
        }
        for (Cidr range : trustedProxies) {
            if (range.contains(bytes)) {
                return true;
            }
        }
        return false;
    }

    /** The address as written when it is an IP literal, never a host name (that would mean a DNS lookup). */
    static String literal(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String candidate = value;
        if (candidate.startsWith("[") && candidate.contains("]")) {
            candidate = candidate.substring(1, candidate.indexOf(']'));
        } else if (IPV4.matcher(candidate.replaceFirst(":\\d{1,5}$", "")).matches()) {
            candidate = candidate.replaceFirst(":\\d{1,5}$", "");
        }
        return bytesOf(candidate) == null ? null : candidate;
    }

    private static byte[] bytesOf(String address) {
        if (address == null) {
            return null;
        }
        boolean v4 = IPV4.matcher(address).matches();
        if (v4 && Arrays.stream(address.split("\\.")).anyMatch(octet -> Integer.parseInt(octet) > 255)) {
            // Out of range: InetAddress would not take it as a literal and would ask DNS instead.
            return null;
        }
        if (!v4 && !(address.contains(":") && IPV6.matcher(address).matches())) {
            return null;
        }
        try {
            // Only literals reach here, which InetAddress parses without touching DNS.
            return InetAddress.getByName(address).getAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private static List<Cidr> parseProxies(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<Cidr> result = new ArrayList<>();
        for (String entry : Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()) {
            Cidr cidr = Cidr.parse(entry);
            if (cidr == null) {
                throw new IllegalStateException("app.trusted-proxies: '" + entry + "' is not an IP address or CIDR range");
            }
            result.add(cidr);
        }
        return List.copyOf(result);
    }

    private record Cidr(byte[] network, int prefix) {
        static Cidr parse(String entry) {
            String[] parts = entry.split("/", 2);
            byte[] network = bytesOf(parts[0]);
            if (network == null) {
                return null;
            }
            int prefix = network.length * 8;
            if (parts.length == 2) {
                try {
                    prefix = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    return null;
                }
                if (prefix < 0 || prefix > network.length * 8) {
                    return null;
                }
            }
            return new Cidr(network, prefix);
        }

        boolean contains(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (address[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (address[full] & mask) == (network[full] & mask);
        }
    }
}
