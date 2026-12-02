package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.target.TargetDtos.AdminRebateView;
import com.buyology.ecommerce.distributor.target.TargetDtos.AdminTargets;
import com.buyology.ecommerce.distributor.target.TargetDtos.QuarterTargetView;
import com.buyology.ecommerce.distributor.target.TargetDtos.RebatePayoutView;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetInput;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Dithari sets quarterly targets and settles closed quarters' rebates (settling pays money: distributor:payments). */
@RestController
@RequestMapping("/api/admin/distributor-targets")
public class AdminTargetController {

    private final TargetService targets;

    public AdminTargetController(TargetService targets) {
        this.targets = targets;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping
    public ResponseEntity<ApiResponse<AdminTargets>> targets(@RequestParam UUID companyId) {
        return ApiResponse.success(targets.adminTargets(companyId), "Targets");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/rebates")
    public ResponseEntity<ApiResponse<List<AdminRebateView>>> rebates(@RequestParam(required = false) String status,
                                                                      @RequestParam(required = false) UUID companyId) {
        return ApiResponse.success(targets.rebates(status, companyId), "Rebates");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PutMapping("/{companyId}/{quarter}")
    public ResponseEntity<ApiResponse<QuarterTargetView>> set(@PathVariable UUID companyId, @PathVariable String quarter,
                                                              @RequestBody TargetInput input) {
        return ApiResponse.success(targets.set(companyId, quarter, input), "Target saved");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @DeleteMapping("/{companyId}/{quarter}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID companyId, @PathVariable String quarter) {
        targets.delete(companyId, quarter);
        return ApiResponse.success(null, "Target removed");
    }

    @PreAuthorize(ProgrammeAdminGuards.SETTLE)
    @PostMapping("/{companyId}/{quarter}/settle")
    public ResponseEntity<ApiResponse<RebatePayoutView>> settle(@PathVariable UUID companyId, @PathVariable String quarter) {
        return ApiResponse.created(targets.settle(companyId, quarter), "Rebate paid as a credit note");
    }
}
