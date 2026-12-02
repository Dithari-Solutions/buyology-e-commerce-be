package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNote;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.AdminCreditNoteView;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.ApplyInput;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Distributor credit notes for Dithari staff (returns, over-payments). */
@RestController
@RequestMapping("/api/admin/distributor-payments/credit-notes")
public class AdminDistributorCreditNoteController {

    private final DistributorCreditNoteService creditNotes;

    public AdminDistributorCreditNoteController(DistributorCreditNoteService creditNotes) {
        this.creditNotes = creditNotes;
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminCreditNoteView>>> list(@RequestParam(required = false) UUID companyId) {
        return ApiResponse.success(creditNotes.adminList(companyId), "Credit notes");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminCreditNoteView>> get(@PathVariable String id) {
        return ApiResponse.success(creditNotes.adminGet(id), "Credit note");
    }

    @PreAuthorize(AdminGuards.MANAGE_PAYMENTS)
    @PostMapping("/{id}/apply")
    @Transactional
    public ResponseEntity<ApiResponse<AdminCreditNoteView>> apply(@PathVariable String id,
                                                                  @RequestBody(required = false) ApplyInput input) {
        DistributorCreditNote note = creditNotes.findAny(id);
        creditNotes.applyTo(note, input == null ? null : input.invoiceIds());
        return ApiResponse.success(creditNotes.adminViews(List.of(note)).get(0), "Credit applied");
    }
}
