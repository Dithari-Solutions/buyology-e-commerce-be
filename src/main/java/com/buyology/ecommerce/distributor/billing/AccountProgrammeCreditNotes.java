package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.programme.credit.ProgrammeCreditNotes;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * The programme's payouts (a settled quarterly rebate, an approved MDF claim) as credit notes on the account's own
 * ledger, so they are listed with the other credit notes, show on the statement and can be applied to invoices.
 *
 * <p>One note per source record, as for every credit note ({@code source} + {@code source_ref} is unique across all
 * companies): a rebate passes {@code <companyId>/<YYYY-Qn>}, an MDF claim its request number. Only the note is
 * issued here; the programme sends its own email and in-app notice for the payout, so no second announcement.
 */
@Component
public class AccountProgrammeCreditNotes implements ProgrammeCreditNotes {

    private final DistributorCreditNoteService notes;
    private final DistributorCreditNoteRepository repository;

    public AccountProgrammeCreditNotes(DistributorCreditNoteService notes, DistributorCreditNoteRepository repository) {
        this.notes = notes;
        this.repository = repository;
    }

    // MANDATORY: a note is only ever issued as part of the settlement that records it, so both commit or neither.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Issued issue(Issue request) {
        DistributorCreditNote note = notes.issue(new DistributorCreditNoteService.Issue(request.companyId(),
                DistributorCreditNote.Source.valueOf(request.source().name()), request.sourceRef(), request.amount(),
                request.currency(), request.memo(), null, null, null, null, request.actorUserId(), request.actorName()));
        return new Issued(note.getNumber(), note.getIssuedAt(), note.getAmount(), note.getCurrency());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean onAccount(UUID companyId, String number) {
        return number != null && !number.isBlank() && repository.existsByCompanyIdAndNumber(companyId, number);
    }
}
