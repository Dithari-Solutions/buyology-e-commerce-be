package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.AdminAllocationView;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.CreateInput;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.ExpireInput;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.ExtendInput;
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

/** Allocations Dithari reserves for distributors: create, extend, end, list. */
@RestController
@RequestMapping("/api/admin/distributor-allocations")
public class AdminDistributorAllocationController {

    private final DistributorAllocationService allocations;

    public AdminDistributorAllocationController(DistributorAllocationService allocations) {
        this.allocations = allocations;
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminAllocationView>>> list(@RequestParam(required = false) UUID companyId,
                                                                       @RequestParam(required = false) String status,
                                                                       @RequestParam(required = false) String q) {
        return ApiResponse.success(allocations.adminList(companyId, status, q), "Allocations");
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminAllocationView>> get(@PathVariable String id) {
        return ApiResponse.success(allocations.adminGet(id), "Allocation");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping
    public ResponseEntity<ApiResponse<AdminAllocationView>> create(@RequestBody CreateInput input) {
        return ApiResponse.created(allocations.adminCreate(input, SecurityUtils.currentUserId()), "Allocation created");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/extend")
    public ResponseEntity<ApiResponse<AdminAllocationView>> extend(@PathVariable String id, @RequestBody ExtendInput input) {
        return ApiResponse.success(allocations.adminExtend(id, input, SecurityUtils.currentUserId()), "Allocation extended");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/expire")
    public ResponseEntity<ApiResponse<AdminAllocationView>> expire(@PathVariable String id,
                                                                   @RequestBody(required = false) ExpireInput input) {
        return ApiResponse.success(allocations.adminExpire(id, input, SecurityUtils.currentUserId()), "Allocation ended");
    }
}
