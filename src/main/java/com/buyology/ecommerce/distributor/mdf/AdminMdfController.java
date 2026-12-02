package com.buyology.ecommerce.distributor.mdf;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.AdminRequestView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.BalanceView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimDecisionInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.DecisionInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Dithari pre-approves MDF requests and decides claims (paying one needs distributor:payments). */
@RestController
@RequestMapping("/api/admin/distributor-mdf")
public class AdminMdfController {

    private final MdfService mdf;

    public AdminMdfController(MdfService mdf) {
        this.mdf = mdf;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/requests")
    public ResponseEntity<ApiResponse<List<AdminRequestView>>> list(@RequestParam(required = false) UUID companyId,
                                                                    @RequestParam(required = false) String status) {
        return ApiResponse.success(mdf.adminList(companyId, status), "Marketing fund requests");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/requests/{id}")
    public ResponseEntity<ApiResponse<AdminRequestView>> get(@PathVariable String id) {
        return ApiResponse.success(mdf.adminGet(id), "Marketing fund request");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping("/requests/{id}/decision")
    public ResponseEntity<ApiResponse<AdminRequestView>> decide(@PathVariable String id, @RequestBody DecisionInput input) {
        return ApiResponse.success(mdf.decide(id, input), "Request decided");
    }

    @PreAuthorize(ProgrammeAdminGuards.DECIDE_CLAIM)
    @PostMapping("/requests/{id}/claim/decision")
    public ResponseEntity<ApiResponse<AdminRequestView>> decideClaim(@PathVariable String id, @RequestBody ClaimDecisionInput input) {
        return ApiResponse.success(mdf.decideClaim(id, input), "Claim decided");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/requests/{id}/proofs/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> proofUrl(@PathVariable String id, @PathVariable UUID fileId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", mdf.adminProofUrl(id, fileId)));
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/balance")
    public ResponseEntity<ApiResponse<BalanceView>> balance(@RequestParam UUID companyId) {
        return ApiResponse.success(mdf.balance(companyId), "Marketing fund balance");
    }
}
