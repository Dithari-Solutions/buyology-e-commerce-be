package com.buyology.ecommerce.distributor.allocation;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.AllocationView;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.ReleaseInput;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Stock Dithari reserved for this distributor; ordering from it is a checkout line with an allocationId. */
@RestController
@RequestMapping("/api/distributor/allocations")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorAllocationController {

    private final DistributorAccess access;
    private final DistributorAllocationService allocations;

    public DistributorAllocationController(DistributorAccess access, DistributorAllocationService allocations) {
        this.access = access;
        this.allocations = allocations;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<AllocationView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.ALLOCATIONS_VIEW);
        return ApiResponse.success(allocations.list(me.companyId()), "Allocations");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AllocationView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.ALLOCATIONS_VIEW);
        return ApiResponse.success(allocations.get(me.companyId(), id), "Allocation");
    }

    @PostMapping("/{id}/release")
    public ResponseEntity<ApiResponse<AllocationView>> release(@PathVariable String id, @RequestBody ReleaseInput input) {
        DistributorPrincipal me = access.require(DistributorAction.ALLOCATIONS_VIEW);
        return ApiResponse.success(allocations.release(me, id, input), "Units released");
    }
}
