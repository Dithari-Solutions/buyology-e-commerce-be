package com.buyology.ecommerce.distributor.company.controller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AccountView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.ProfileInput;
import com.buyology.ecommerce.distributor.company.service.DistributorCompanyService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The owner's edit of the company profile: contact details, billing address, delivery notes. */
@RestController
@RequestMapping("/api/distributor/account")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorProfileController {

    private final DistributorAccess access;
    private final DistributorCompanyService companies;

    public DistributorProfileController(DistributorAccess access, DistributorCompanyService companies) {
        this.access = access;
        this.companies = companies;
    }

    @PatchMapping("/profile")
    public ResponseEntity<ApiResponse<AccountView>> update(@RequestBody ProfileInput input) {
        DistributorPrincipal me = access.require(DistributorAction.APPLICATION_EDIT);
        return ApiResponse.success(companies.updateProfile(me, input), "Company profile saved");
    }
}
