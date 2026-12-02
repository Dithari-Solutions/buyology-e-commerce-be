package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AdminMemberUpdate;
import com.buyology.ecommerce.distributor.company.CompanyDtos.CompanyInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.CompanyView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.InviteInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.StoreOption;
import com.buyology.ecommerce.distributor.company.CompanyDtos.TeamMemberView;
import com.buyology.ecommerce.distributor.company.service.DistributorCompanyService;
import com.buyology.ecommerce.distributor.company.service.DistributorTeamService;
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

/** Distributor companies and their teams, for Dithari staff. */
@RestController
@RequestMapping("/api/admin/distributors")
public class AdminDistributorController {

    private final DistributorCompanyService companies;
    private final DistributorTeamService team;

    public AdminDistributorController(DistributorCompanyService companies, DistributorTeamService team) {
        this.companies = companies;
        this.team = team;
    }

    @PreAuthorize(AdminGuards.VIEW_COMPANIES)
    @GetMapping
    public ResponseEntity<ApiResponse<List<CompanyView>>> list(@RequestParam(required = false) String status,
                                                               @RequestParam(required = false) String countryCode,
                                                               @RequestParam(required = false) String q) {
        return ApiResponse.success(companies.list(status, countryCode, q), "Distributors");
    }

    @PreAuthorize(AdminGuards.VIEW_COMPANIES)
    @GetMapping("/stores")
    public ResponseEntity<ApiResponse<List<StoreOption>>> stores(@RequestParam(required = false) String countryCode) {
        return ApiResponse.success(companies.stores(countryCode), "Stores");
    }

    @PreAuthorize(AdminGuards.MANAGE_COMPANIES)
    @PostMapping
    public ResponseEntity<ApiResponse<CompanyView>> create(@RequestBody CompanyInput input) {
        return ApiResponse.created(companies.create(input, SecurityUtils.currentUserId()), "Distributor created and owner invited");
    }

    @PreAuthorize(AdminGuards.VIEW_COMPANIES)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<CompanyView>> get(@PathVariable UUID id) {
        return ApiResponse.success(companies.get(id), "Distributor");
    }

    @PreAuthorize(AdminGuards.MANAGE_COMPANIES)
    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<CompanyView>> update(@PathVariable UUID id, @RequestBody CompanyInput input) {
        return ApiResponse.success(companies.update(id, input), "Distributor saved");
    }

    @PreAuthorize(AdminGuards.MANAGE_COMPANIES)
    @PostMapping("/{id}/members")
    public ResponseEntity<ApiResponse<TeamMemberView>> invite(@PathVariable UUID id, @RequestBody InviteInput input) {
        return ApiResponse.created(team.invite(id, input == null ? null : input.name(), input == null ? null : input.email(),
                input == null ? null : input.role(), SecurityUtils.currentUserId()), "Invite sent");
    }

    @PreAuthorize(AdminGuards.MANAGE_COMPANIES)
    @PostMapping("/{id}/members/{memberId}/resend-invite")
    public ResponseEntity<ApiResponse<TeamMemberView>> resend(@PathVariable UUID id, @PathVariable UUID memberId) {
        return ApiResponse.success(team.resend(id, memberId, SecurityUtils.currentUserId()), "Invite sent again");
    }

    @PreAuthorize(AdminGuards.MANAGE_COMPANIES)
    @PatchMapping("/{id}/members/{memberId}")
    public ResponseEntity<ApiResponse<TeamMemberView>> updateMember(@PathVariable UUID id, @PathVariable UUID memberId,
                                                                    @RequestBody AdminMemberUpdate update) {
        return ApiResponse.success(companies.adminUpdateMember(id, memberId, update, SecurityUtils.currentUserId()),
                "Team member saved");
    }
}
