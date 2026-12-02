package com.buyology.ecommerce.monitor;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

/**
 * Sentinel's collector, recognised by its {@link MonitorToken}. It holds {@code ROLE_MONITOR} and nothing
 * else, and is a person nowhere: the principal is not a user id, so code that looks for one finds none.
 *
 * <p>The credentials are always null. The token itself is never kept on the request.
 */
public final class MonitorAuthentication extends AbstractAuthenticationToken {

    public static final String ROLE = "MONITOR";

    private static final String PRINCIPAL = "sentinel-monitor";

    public MonitorAuthentication() {
        super(List.of(new SimpleGrantedAuthority("ROLE_" + ROLE)));
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public Object getPrincipal() {
        return PRINCIPAL;
    }
}
