package com.buyology.ecommerce.admin.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditActions;
import com.buyology.ecommerce.common.audit.AuditDetails;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.role.PrivilegedAccounts;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class AdminInactivityService {

    private static final Logger log = LoggerFactory.getLogger(AdminInactivityService.class);

    @Value("${inactivity.block-after-days:90}")
    private int blockAfterDays;

    private final UserRepository userRepository;
    private final AuthCredentialRepository authCredentialRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRoleRepository userRoleRepository;
    private final AuditService auditService;

    public AdminInactivityService(UserRepository userRepository,
                                  AuthCredentialRepository authCredentialRepository,
                                  RefreshTokenRepository refreshTokenRepository,
                                  UserRoleRepository userRoleRepository,
                                  AuditService auditService) {
        this.userRepository = userRepository;
        this.authCredentialRepository = authCredentialRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRoleRepository = userRoleRepository;
        this.auditService = auditService;
    }

    // ── Scheduled daily auto-block ────────────────────────────────────────────

    @Scheduled(cron = "0 0 1 * * *") // runs every day at 01:00
    @Transactional
    public void autoBlockInactiveUsers() {
        int blocked = blockInactiveUsers();
        if (blocked > 0) {
            log.info("Auto-block: suspended {} user(s) inactive for more than {} days", blocked, blockAfterDays);
        }
    }

    // ── Manual trigger ────────────────────────────────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<String>> triggerInactivityBlock() {
        int blocked = blockInactiveUsers();
        String msg = blocked == 0
                ? "No inactive users found to block"
                : "Blocked " + blocked + " user(s) inactive for more than " + blockAfterDays + " days";
        return ApiResponse.success(null, msg);
    }

    // ── Manual block / unblock individual user ────────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<String>> blockUser(UUID userId) {
        Users user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "User not found");
        }
        // user:block is a customer-service permission. It stops short of the dashboard's own accounts:
        // blocking ends their sessions too, so anyone holding it could lock every superadmin out.
        if (user.getUserType() == Users.UserType.ADMIN && !SecurityUtils.isSuperAdmin()) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "Only a Super Admin can block an admin account");
        }
        if ("SUSPENDED".equals(user.getStatus())) {
            return ApiResponse.failure(HttpStatus.CONFLICT, "User is already blocked");
        }
        if (isLastActiveSuperadmin(userId)) {
            return ApiResponse.failure(HttpStatus.CONFLICT,
                    "This is the only active Super Admin. Promote someone else before blocking this account.");
        }
        suspendUser(user);
        auditPrivileged(AuditActions.ADMIN_DEACTIVATE, user);
        return ApiResponse.success(null, "User blocked successfully");
    }

    @Transactional
    public ResponseEntity<ApiResponse<String>> unblockUser(UUID userId) {
        Users user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "User not found");
        }
        // The same line as blockUser: a block on one of the dashboard's own accounts is a superadmin's
        // decision, and letting user:block lift it would let staff undo it for a rogue admin or supplier.
        if (user.getUserType() == Users.UserType.ADMIN && !SecurityUtils.isSuperAdmin()) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "Only a Super Admin can unblock an admin account");
        }
        if (!"SUSPENDED".equals(user.getStatus())) {
            return ApiResponse.failure(HttpStatus.CONFLICT, "User is not currently blocked");
        }
        user.setStatus("ACTIVE");
        userRepository.save(user);
        auditPrivileged(AuditActions.ADMIN_REACTIVATE, user);
        return ApiResponse.success(null, "User unblocked successfully");
    }

    /**
     * Blocking or unblocking a dashboard account is recorded for Sentinel; a customer's is not, since it
     * changes nobody's access to the dashboard. The nightly job only ever blocks customers.
     */
    private void auditPrivileged(String action, Users user) {
        List<String> roles = userRoleRepository.findRoleNamesByUserId(user.getId());
        if (PrivilegedAccounts.isPrivileged(user.getUserType(), roles)) {
            auditService.logSuccess(action, AuditActions.USERS, user.getId().toString(),
                    AuditDetails.of(AuditDetails.ROLE, AuditDetails.names(roles)));
        }
    }

    // ── Internal helpers ──────────────────────────────────────────────────────

    /** Whether no other superadmin could still sign in and undo a block of this one. */
    private boolean isLastActiveSuperadmin(UUID userId) {
        List<UUID> superadmins = userRoleRepository.findUserIdsByRoleName("SUPERADMIN");
        return superadmins.contains(userId) && superadmins.stream()
                .filter(id -> !id.equals(userId))
                .map(id -> userRepository.findById(id).orElse(null))
                .noneMatch(other -> other != null && "ACTIVE".equals(other.getStatus()));
    }

    private int blockInactiveUsers() {
        Instant cutoff = Instant.now().minus(blockAfterDays, ChronoUnit.DAYS);
        List<Users> inactiveUsers = userRepository.findInactiveCustomersToBlock(cutoff);
        for (Users user : inactiveUsers) {
            suspendUser(user);
        }
        return inactiveUsers.size();
    }

    private void suspendUser(Users user) {
        user.setStatus("SUSPENDED");
        userRepository.save(user);

        Instant now = Instant.now();
        List<AuthCredentials> credentials = authCredentialRepository.findByUserId(user.getId());
        for (AuthCredentials cred : credentials) {
            int revoked = refreshTokenRepository.revokeSessions(cred, RefreshToken.RevokeReason.ADMIN_ACTION, now);
            if (revoked > 0) {
                log.debug("Revoked {} token(s) for suspended user {}", revoked, user.getId());
            }
        }
    }
}
