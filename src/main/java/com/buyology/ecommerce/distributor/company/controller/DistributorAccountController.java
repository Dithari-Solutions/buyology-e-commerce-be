package com.buyology.ecommerce.distributor.company.controller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AccountView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.ApprovalLimitInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.InviteInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.RoleInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.SessionView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.TeamMemberView;
import com.buyology.ecommerce.distributor.company.service.DistributorCompanyService;
import com.buyology.ecommerce.distributor.company.service.DistributorTeamService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** The signed-in member's session and account, and the team (managed by the owner). */
@RestController
@RequestMapping("/api/distributor")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorAccountController {

    private final DistributorAccess access;
    private final DistributorCompanyService companies;
    private final DistributorTeamService team;

    public DistributorAccountController(DistributorAccess access, DistributorCompanyService companies,
                                        DistributorTeamService team) {
        this.access = access;
        this.companies = companies;
        this.team = team;
    }

    @GetMapping("/session")
    public ResponseEntity<ApiResponse<SessionView>> session() {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(companies.session(me), "Session");
    }

    @GetMapping("/account")
    public ResponseEntity<ApiResponse<AccountView>> account() {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(companies.account(me.companyId()), "Account");
    }

    @GetMapping("/team/members")
    public ResponseEntity<ApiResponse<List<TeamMemberView>>> members() {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(team.members(me.companyId()), "Team");
    }

    @PostMapping("/team/invites")
    public ResponseEntity<ApiResponse<TeamMemberView>> invite(@RequestBody InviteInput input) {
        DistributorPrincipal me = access.require(DistributorAction.TEAM_MANAGE);
        return ApiResponse.created(team.invite(me.companyId(), input == null ? null : input.name(),
                input == null ? null : input.email(), input == null ? null : input.role(), me.userId()), "Invite sent");
    }

    @PostMapping("/team/invites/{memberId}/resend")
    public ResponseEntity<ApiResponse<TeamMemberView>> resend(@PathVariable UUID memberId) {
        DistributorPrincipal me = access.require(DistributorAction.TEAM_MANAGE);
        return ApiResponse.success(team.resend(me.companyId(), memberId, me.userId()), "Invite sent again");
    }

    @DeleteMapping("/team/invites/{memberId}")
    public ResponseEntity<ApiResponse<Void>> revoke(@PathVariable UUID memberId) {
        DistributorPrincipal me = access.require(DistributorAction.TEAM_MANAGE);
        team.revokeInvite(me.companyId(), memberId);
        return ApiResponse.success(null, "Invite cancelled");
    }

    @PutMapping("/team/members/{memberId}/role")
    public ResponseEntity<ApiResponse<TeamMemberView>> role(@PathVariable UUID memberId, @RequestBody RoleInput input) {
        DistributorPrincipal me = access.require(DistributorAction.TEAM_MANAGE);
        return ApiResponse.success(team.changeRole(me.companyId(), memberId, input == null ? null : input.role()), "Role changed");
    }

    @PutMapping("/team/members/{memberId}/approval-limit")
    public ResponseEntity<ApiResponse<TeamMemberView>> approvalLimit(@PathVariable UUID memberId,
                                                                     @RequestBody ApprovalLimitInput input) {
        DistributorPrincipal me = access.require(DistributorAction.TEAM_MANAGE);
        return ApiResponse.success(team.setApprovalLimit(me.companyId(), memberId, input == null ? null : input.approvalLimit()),
                "Approval limit saved");
    }

    @DeleteMapping("/team/members/{memberId}")
    public ResponseEntity<ApiResponse<Void>> remove(@PathVariable UUID memberId) {
        DistributorPrincipal me = access.require(DistributorAction.TEAM_MANAGE);
        team.remove(me.companyId(), memberId, me.memberId());
        return ApiResponse.success(null, "Team member removed");
    }
}
