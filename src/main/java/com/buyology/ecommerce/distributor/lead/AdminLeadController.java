package com.buyology.ecommerce.distributor.lead;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.lead.LeadDtos.AdminLeadView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.LeadInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ReassignInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Dithari staff create leads, assign and reassign them to distributors, and follow them. */
@RestController
@RequestMapping("/api/admin/distributor-leads")
public class AdminLeadController {

    private final LeadService leads;

    public AdminLeadController(LeadService leads) {
        this.leads = leads;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminLeadView>>> list(@RequestParam(required = false) UUID companyId,
                                                                 @RequestParam(required = false) String status,
                                                                 @RequestParam(required = false) String q) {
        return ApiResponse.success(leads.adminList(companyId, status, q), "Leads");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminLeadView>> get(@PathVariable String id) {
        return ApiResponse.success(leads.adminGet(id), "Lead");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping
    public ResponseEntity<ApiResponse<AdminLeadView>> create(@RequestBody LeadInput input) {
        return ApiResponse.created(leads.create(input), "Lead assigned");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminLeadView>> update(@PathVariable String id, @RequestBody LeadInput input) {
        return ApiResponse.success(leads.update(id, input), "Lead saved");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping("/{id}/reassign")
    public ResponseEntity<ApiResponse<AdminLeadView>> reassign(@PathVariable String id, @RequestBody ReassignInput input) {
        return ApiResponse.success(leads.reassign(id, input), "Lead reassigned");
    }
}
