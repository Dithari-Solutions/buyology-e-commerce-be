package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.AdminResellerView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Dithari staff: a distributor's reseller network, read only (the distributor manages it). */
@RestController
@RequestMapping("/api/admin/distributor-resellers")
public class AdminResellerController {

    private final ResellerService resellers;

    public AdminResellerController(ResellerService resellers) {
        this.resellers = resellers;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminResellerView>>> list(@RequestParam UUID companyId) {
        return ApiResponse.success(resellers.adminList(companyId), "Resellers");
    }
}
