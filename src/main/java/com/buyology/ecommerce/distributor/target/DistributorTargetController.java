package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetsOverview;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The distributor's quarterly targets and rebates: owner, buyer and finance. */
@RestController
@RequestMapping("/api/distributor/targets")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorTargetController {

    private final DistributorAccess access;
    private final TargetService targets;

    public DistributorTargetController(DistributorAccess access, TargetService targets) {
        this.access = access;
        this.targets = targets;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<TargetsOverview>> overview() {
        DistributorPrincipal me = access.require(DistributorAction.TARGETS_VIEW);
        return ApiResponse.success(targets.overview(me.companyId()), "Targets");
    }
}
