package com.buyology.ecommerce.distributor.lead;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ConvertInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.LeadView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.NoteInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ReasonInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.StepInput;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Leads Dithari passed on to this distributor. Owners and buyers work them. */
@RestController
@RequestMapping("/api/distributor/leads")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorLeadController {

    private final DistributorAccess access;
    private final LeadService leads;

    public DistributorLeadController(DistributorAccess access, LeadService leads) {
        this.access = access;
        this.leads = leads;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<LeadView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.list(me.companyId()), "Leads");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<LeadView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.get(me.companyId(), id), "Lead");
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<ApiResponse<LeadView>> accept(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.accept(me, id), "Lead accepted");
    }

    @PostMapping("/{id}/decline")
    public ResponseEntity<ApiResponse<LeadView>> decline(@PathVariable String id, @RequestBody ReasonInput input) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.decline(me, id, input), "Lead declined");
    }

    @PostMapping("/{id}/advance")
    public ResponseEntity<ApiResponse<LeadView>> advance(@PathVariable String id, @RequestBody StepInput input) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.advance(me, id, input), "Lead updated");
    }

    @PostMapping("/{id}/lost")
    public ResponseEntity<ApiResponse<LeadView>> lost(@PathVariable String id, @RequestBody ReasonInput input) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.lost(me, id, input), "Lead marked lost");
    }

    @PostMapping("/{id}/convert")
    public ResponseEntity<ApiResponse<LeadView>> convert(@PathVariable String id, @RequestBody ConvertInput input) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.convert(me, id, input), "Lead converted");
    }

    @PostMapping("/{id}/notes")
    public ResponseEntity<ApiResponse<LeadView>> note(@PathVariable String id, @RequestBody NoteInput input) {
        DistributorPrincipal me = access.require(DistributorAction.LEADS_MANAGE);
        return ApiResponse.success(leads.addNote(me, id, input), "Note added");
    }
}
