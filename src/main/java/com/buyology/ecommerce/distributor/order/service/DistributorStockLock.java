package com.buyology.ecommerce.distributor.order.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Serialises the moments distributor stock is promised: placing an order (or approving one) checks the
 * free stock and then writes the order that holds it, and two of those interleaving could both see the
 * same last units. A transaction-scoped Postgres advisory lock makes them take turns, on either server;
 * it is released when the transaction ends. B2B order volume is low, so one lock for all items is enough.
 */
@Component
public class DistributorStockLock {

    /** Any fixed number; it only has to differ from other advisory locks in this database. */
    static final long KEY = 0x44495354524942L; // "DISTRIB"

    private final JdbcTemplate jdbc;

    public DistributorStockLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Must be called inside the transaction that writes the order. */
    public void acquire() {
        jdbc.execute("SELECT pg_advisory_xact_lock(" + KEY + ")");
    }
}
