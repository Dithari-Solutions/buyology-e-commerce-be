package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.ApplyInput;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.CreditNoteView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The account's credit notes, and applying what is left of one to open invoices. */
@RestController
@RequestMapping("/api/distributor/credit-notes")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorCreditNoteController {

    private final DistributorAccess access;
    private final DistributorCreditNoteService creditNotes;

    public DistributorCreditNoteController(DistributorAccess access, DistributorCreditNoteService creditNotes) {
        this.access = access;
        this.creditNotes = creditNotes;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<CreditNoteView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.INVOICES_VIEW);
        return ApiResponse.success(creditNotes.list(me.companyId()), "Credit notes");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<CreditNoteView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.INVOICES_VIEW);
        return ApiResponse.success(creditNotes.get(me.companyId(), id), "Credit note");
    }

    @PostMapping("/{id}/apply")
    @Transactional
    public ResponseEntity<ApiResponse<CreditNoteView>> apply(@PathVariable String id,
                                                             @RequestBody(required = false) ApplyInput input) {
        DistributorPrincipal me = access.require(DistributorAction.INVOICES_PAY);
        DistributorCreditNote note = creditNotes.find(me.companyId(), id);
        creditNotes.applyTo(note, input == null ? null : input.invoiceIds());
        return ApiResponse.success(creditNotes.views(List.of(note)).get(0), "Credit applied");
    }
}
