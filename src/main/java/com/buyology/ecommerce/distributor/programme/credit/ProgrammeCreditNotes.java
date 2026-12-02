package com.buyology.ecommerce.distributor.programme.credit;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * How the programme pays money out: a credit note on the distributor's account, left as credit (not applied to an
 * invoice). Rebate settlement and approved MDF claims call only this.
 *
 * <p>Implemented on the account's own credit-note ledger ({@code billing.AccountProgrammeCreditNotes}), so these
 * notes are listed with the return and over-payment ones, show on the statement and can pay invoices.
 */
public interface ProgrammeCreditNotes {

    enum Source { REBATE, MDF }

    /**
     * {@code sourceRef} identifies the paid record: one note per source record. It is unique across all companies,
     * so a rebate passes {@code <companyId>/2026-Q3}, an MDF claim its request number ("MDF-261129-0042").
     */
    record Issue(UUID companyId, Source source, String sourceRef, BigDecimal amount, String currency, String memo,
                 UUID actorUserId, String actorName) {}

    record Issued(String number, Instant issuedAt, BigDecimal amount, String currency) {}

    /** Issues the note, or returns the one already issued for the same source record. */
    Issued issue(Issue request);

    /** Whether a note with this number is on the company's account. */
    boolean onAccount(UUID companyId, String number);
}
