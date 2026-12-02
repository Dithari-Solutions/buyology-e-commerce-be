package com.buyology.ecommerce.distributor.programme.notice;

import com.buyology.ecommerce.distributor.common.AfterCommit;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Publishes in-app notices after commit, and keeps the "sent once" ledger of the reminder jobs.
 *
 * <p>{@link #firstTime} claims a reminder inside the caller's transaction with an INSERT that does nothing when
 * the key exists. The reminder's email is sent after that same transaction commits, so a run that fails rolls back
 * its claims and sends nothing, and two servers running the same job send each reminder once.
 */
@Component
public class ProgrammeNotices {

    private final ApplicationEventPublisher publisher;
    private final JdbcTemplate jdbc;

    public ProgrammeNotices(ApplicationEventPublisher publisher, JdbcTemplate jdbc) {
        this.publisher = publisher;
        this.jdbc = jdbc;
    }

    public void publish(UUID companyId, Set<DistributorMember.Role> roles, Set<UUID> memberIds, String event,
                        Map<String, Object> params, String href) {
        DistributorNotice notice = new DistributorNotice(companyId, roles == null ? Set.of() : Set.copyOf(roles),
                memberIds == null ? Set.of() : Set.copyOf(memberIds), event,
                params == null ? Map.of() : new LinkedHashMap<>(params), href);
        AfterCommit.run(() -> publisher.publishEvent(notice));
    }

    /** True the first time (company, kind, key) is claimed; false when that reminder already went out. */
    public boolean firstTime(UUID companyId, String kind, String key, Instant now) {
        String subject = key.length() > 120 ? key.substring(0, 120) : key;
        int inserted = jdbc.update("INSERT INTO distributor_programme_notices (id, company_id, kind, subject_key, sent_at) "
                        + "VALUES (?, ?, ?, ?, ?) ON CONFLICT (company_id, kind, subject_key) DO NOTHING",
                UUID.randomUUID(), companyId, kind, subject, Timestamp.from(now));
        return inserted == 1;
    }

    /** Params in the order given: {@code params("company", name, "hours", 48)}. */
    public static Map<String, Object> params(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) out.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return out;
    }
}
