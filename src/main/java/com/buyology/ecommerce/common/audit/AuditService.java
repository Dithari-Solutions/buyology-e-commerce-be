package com.buyology.ecommerce.common.audit;

import com.buyology.ecommerce.infrastructure.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

/**
 * Records sensitive actions for forensic / compliance purposes.
 * Call sites use {@link #log(String, String, String, String, String)} with structured action codes
 * (e.g. {@code AUTH_LOGIN}, {@code MFA_VERIFY}, {@code ADMIN_ROLE_ASSIGN}; see {@link AuditActions}).
 *
 * <p>The write is async so audit never blocks the request hot path, but the actor, IP and user agent
 * are read here, on the caller's thread. The request and the security context are both bound to that
 * thread. This method used to be {@code @Async} itself and read them on the pool thread, where both are
 * gone, so the actor, IP and user-agent columns were empty on nearly every row.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private static final int MAX_USER_AGENT = 500;

    private final AuditEventWriter writer;
    private final ClientIpResolver clientIpResolver;

    public AuditService(AuditEventWriter writer, ClientIpResolver clientIpResolver) {
        this.writer = writer;
        this.clientIpResolver = clientIpResolver;
    }

    public void log(String action, String entityType, String entityId, String outcome, String metadata) {
        try {
            AuditEvent event = new AuditEvent();
            event.setAction(action);
            event.setEntityType(entityType);
            event.setEntityId(entityId);
            event.setOutcome(outcome);
            event.setMetadata(metadata);
            event.setActorId(currentActorId());
            HttpServletRequest req = currentRequest();
            if (req != null) {
                event.setIpAddress(clientIpResolver.resolve(req));
                String ua = req.getHeader("User-Agent");
                if (ua != null && ua.length() > MAX_USER_AGENT) ua = ua.substring(0, MAX_USER_AGENT);
                event.setUserAgent(ua);
            }
            writer.write(event);
        } catch (Exception e) {
            // Audit must never fail the action it records.
            log.warn("AuditService could not record action={}: {}", action, e.getClass().getSimpleName());
        }
    }

    public void logSuccess(String action, String entityType, String entityId) {
        log(action, entityType, entityId, "SUCCESS", null);
    }

    /** A successful change with its {@link AuditDetails} (role and permission names only). */
    public void logSuccess(String action, String entityType, String entityId, String details) {
        log(action, entityType, entityId, "SUCCESS", details);
    }

    public void logFailure(String action, String entityType, String entityId, String reason) {
        log(action, entityType, entityId, "FAILURE", reason);
    }

    /** The signed-in account's user id, as JwtAuthenticationFilter sets it; null for anyone else. */
    private UUID currentActorId() {
        try {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof UUID id) return id;
        } catch (Exception ignored) {}
        return null;
    }

    private HttpServletRequest currentRequest() {
        try {
            var attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes sra) return sra.getRequest();
        } catch (Exception ignored) {}
        return null;
    }
}
