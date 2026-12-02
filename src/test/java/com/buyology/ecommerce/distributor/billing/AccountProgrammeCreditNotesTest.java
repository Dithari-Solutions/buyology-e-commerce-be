package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.programme.credit.ProgrammeCreditNotes;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The programme's payouts land on the account's own credit-note ledger (checkpoint 2, parts A and B merged). */
class AccountProgrammeCreditNotesTest {

    final DistributorCreditNoteService service = mock(DistributorCreditNoteService.class);
    final DistributorCreditNoteRepository repository = mock(DistributorCreditNoteRepository.class);
    final AccountProgrammeCreditNotes notes = new AccountProgrammeCreditNotes(service, repository);

    @Test
    void aRebateIsIssuedOnTheAccountLedgerAndShowsOnlyItsQuarter() {
        UUID company = UUID.randomUUID();
        DistributorCreditNote note = new DistributorCreditNote();
        note.setNumber("CN-261129-0042");
        note.setSource(DistributorCreditNote.Source.REBATE);
        note.setSourceRef(company + "/2026-Q3");
        note.setAmount(new BigDecimal("2122.00"));
        note.setCurrency("USD");
        note.setIssuedAt(Instant.parse("2026-11-29T10:00:00Z"));
        when(service.issue(any())).thenReturn(note);

        ProgrammeCreditNotes.Issued issued = notes.issue(new ProgrammeCreditNotes.Issue(company, ProgrammeCreditNotes.Source.REBATE,
                company + "/2026-Q3", new BigDecimal("2122.00"), "USD", "Rebate Q3 2026", null, "Dithari"));

        ArgumentCaptor<DistributorCreditNoteService.Issue> sent = ArgumentCaptor.forClass(DistributorCreditNoteService.Issue.class);
        verify(service).issue(sent.capture());
        assertThat(sent.getValue().companyId()).isEqualTo(company);
        assertThat(sent.getValue().source()).isEqualTo(DistributorCreditNote.Source.REBATE);
        assertThat(sent.getValue().sourceRef()).isEqualTo(company + "/2026-Q3");
        assertThat(sent.getValue().amount()).isEqualByComparingTo("2122.00");
        assertThat(issued.number()).isEqualTo("CN-261129-0042");
        assertThat(issued.amount()).isEqualByComparingTo("2122.00");
        // The company id only keeps references unique; people see the quarter.
        assertThat(note.displayRef()).isEqualTo("2026-Q3");
    }

    @Test
    void anMdfClaimKeepsItsRequestNumber() {
        DistributorCreditNote note = new DistributorCreditNote();
        note.setSource(DistributorCreditNote.Source.MDF);
        note.setSourceRef("MDF-261129-0042");
        assertThat(note.displayRef()).isEqualTo("MDF-261129-0042");
    }

    @Test
    void everyProgrammeSourceExistsOnTheLedger() {
        for (ProgrammeCreditNotes.Source source : ProgrammeCreditNotes.Source.values()) {
            assertThat(DistributorCreditNote.Source.valueOf(source.name())).isNotNull();
        }
    }

    @Test
    void onlyTheCompanysOwnNotesAreOnItsAccount() {
        UUID company = UUID.randomUUID();
        when(repository.existsByCompanyIdAndNumber(company, "CN-261129-0042")).thenReturn(true);
        assertThat(notes.onAccount(company, "CN-261129-0042")).isTrue();
        assertThat(notes.onAccount(UUID.randomUUID(), "CN-261129-0042")).isFalse();
        assertThat(notes.onAccount(company, " ")).isFalse();
    }
}
