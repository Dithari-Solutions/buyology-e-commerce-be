package com.buyology.ecommerce.admin.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * {@code user:block} is a customer-service permission. It must not reach the people who hold the
 * keys: blocking suspends the account and ends its sessions, so whoever held it could suspend every
 * superadmin and leave recovery to a change in the database.
 */
class AdminBlockUserTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final AdminInactivityService service =
            new AdminInactivityService(users, credentials, refreshTokens, roles, mock(AuditService.class));

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private void signedInWith(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                UUID.randomUUID(), null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private Users account(Users.UserType type, String status) {
        Users user = new Users();
        user.setId(UUID.randomUUID());
        user.setUserType(type);
        user.setStatus(status);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    private void superadmins(Users... holders) {
        when(roles.findUserIdsByRoleName("SUPERADMIN"))
                .thenReturn(Arrays.stream(holders).map(Users::getId).toList());
    }

    private int block(Users user) {
        return service.blockUser(user.getId()).getStatusCode().value();
    }

    @Test
    void aStaffMemberWithUserBlockCanStillBlockACustomer() {
        signedInWith("ROLE_ADMIN", "user:block");
        Users customer = account(Users.UserType.CUSTOMER, "ACTIVE");
        AuthCredentials login = new AuthCredentials();
        when(credentials.findByUserId(customer.getId())).thenReturn(List.of(login));

        assertEquals(200, block(customer));

        assertEquals("SUSPENDED", customer.getStatus());
        verify(refreshTokens).revokeSessions(eq(login), eq(RefreshToken.RevokeReason.ADMIN_ACTION), any(Instant.class));
    }

    @Test
    void aStaffMemberCannotBlockASuperadmin() {
        signedInWith("ROLE_ADMIN", "user:block");
        Users superadmin = account(Users.UserType.ADMIN, "ACTIVE");
        superadmins(superadmin, account(Users.UserType.ADMIN, "ACTIVE"));

        assertEquals(403, block(superadmin));

        assertEquals("ACTIVE", superadmin.getStatus());
        verify(users, never()).save(any());
    }

    @Test
    void aStaffMemberCannotBlockAnotherAdminAccount() {
        signedInWith("ROLE_ADMIN", "user:block");
        Users admin = account(Users.UserType.ADMIN, "ACTIVE");
        superadmins();

        assertEquals(403, block(admin));
        assertEquals("ACTIVE", admin.getStatus());
    }

    @Test
    void aSuperadminCanBlockARogueAdmin() {
        signedInWith("ROLE_SUPERADMIN");
        Users admin = account(Users.UserType.ADMIN, "ACTIVE");
        superadmins(account(Users.UserType.ADMIN, "ACTIVE"));

        assertEquals(200, block(admin));
        assertEquals("SUSPENDED", admin.getStatus());
    }

    @Test
    void aSuperadminCanBlockAnotherSuperadminWhileOneStaysActive() {
        signedInWith("ROLE_SUPERADMIN");
        Users target = account(Users.UserType.ADMIN, "ACTIVE");
        superadmins(target, account(Users.UserType.ADMIN, "ACTIVE"));

        assertEquals(200, block(target));
    }

    @Test
    void theLastSuperadminCanNeverBeBlocked() {
        signedInWith("ROLE_SUPERADMIN");
        Users last = account(Users.UserType.ADMIN, "ACTIVE");
        superadmins(last);

        assertEquals(409, block(last));
        assertEquals("ACTIVE", last.getStatus());
    }

    @Test
    void superadminsWhoCannotSignInDoNotCountAsTheOneThatStaysActive() {
        signedInWith("ROLE_SUPERADMIN");
        Users target = account(Users.UserType.ADMIN, "ACTIVE");
        Users suspended = account(Users.UserType.ADMIN, "SUSPENDED");
        Users deleted = account(Users.UserType.ADMIN, "DELETED");
        superadmins(target, suspended, deleted);

        assertEquals(409, block(target));
    }

    // ── Unblocking: the same line, from the other side ───────────────────────

    private int unblock(Users user) {
        return service.unblockUser(user.getId()).getStatusCode().value();
    }

    @Test
    void aStaffMemberCannotUndoASuperadminsBlockOfAnAdminAccount() {
        signedInWith("ROLE_ADMIN", "user:block");
        Users rogue = account(Users.UserType.ADMIN, "SUSPENDED");

        assertEquals(403, unblock(rogue));

        assertEquals("SUSPENDED", rogue.getStatus());
        verify(users, never()).save(any());
    }

    @Test
    void aSuperadminCanUnblockAnAdminAccount() {
        signedInWith("ROLE_SUPERADMIN");
        Users admin = account(Users.UserType.ADMIN, "SUSPENDED");

        assertEquals(200, unblock(admin));
        assertEquals("ACTIVE", admin.getStatus());
    }

    @Test
    void aStaffMemberWithUserBlockCanStillUnblockACustomer() {
        signedInWith("ROLE_ADMIN", "user:block");
        Users customer = account(Users.UserType.CUSTOMER, "SUSPENDED");

        assertEquals(200, unblock(customer));
        assertEquals("ACTIVE", customer.getStatus());
    }

    @Test
    void anAccountThatDoesNotExistIsStillA404() {
        signedInWith("ROLE_SUPERADMIN");
        UUID unknown = UUID.randomUUID();
        when(users.findById(unknown)).thenReturn(Optional.empty());

        assertEquals(404, service.blockUser(unknown).getStatusCode().value());
    }
}
