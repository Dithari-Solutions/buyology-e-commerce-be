package com.buyology.ecommerce.distributor.programme;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Serialises programme writes that check a balance and then spend it (submitting an MDF request against the
 * available fund, approving a claim): two of them interleaving could both see the same money. A transaction-scoped
 * Postgres advisory lock per company and area makes them take turns, on either server. It uses the two-key form,
 * which Postgres keeps apart from checkpoint 1's single-key stock lock.
 */
@Component
public class ProgrammeLock {

    public static final int MDF = 0x4D4446; // "MDF"

    private final JdbcTemplate jdbc;

    public ProgrammeLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Must be called inside the transaction that does the write. Both keys are ints, so nothing is interpolated but numbers. */
    public void acquire(int area, UUID companyId) {
        jdbc.execute("SELECT pg_advisory_xact_lock(" + area + ", " + companyId.hashCode() + ")");
    }
}
