package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.role.RbacPolicy;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Supplier approval creates a {@code user_type = ADMIN} account, but a supplier is an outside company
 * rather than staff, so that user type must not turn into {@code ROLE_ADMIN}.
 */
class SupplierRoleAccessTest {

    private final TokenService tokens = mock(TokenService.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, credentials, users, roles,
            mock(RolePermissionRepository.class), mock(UserPermissionRepository.class));

    @BeforeEach
    void anAdminTypeAccount() {
        AuthCredentials credential = new AuthCredentials();
        credential.setId(credentialId);
        credential.setUserId(userId);
        credential.setIsActive(true);
        Users user = new Users();
        user.setId(userId);
        user.setUserType(Users.UserType.ADMIN);
        user.setStatus("ACTIVE");
        when(tokens.validateAccessToken("token")).thenReturn(true);
        when(tokens.getAuthCredentialId("token")).thenReturn(credentialId);
        when(tokens.getAudience("token")).thenReturn("dashboard");
        when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
        when(users.findById(userId)).thenReturn(Optional.of(user));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private List<String> authenticateHolding(String... roleNames) throws Exception {
        when(roles.findRoleNamesByUserId(userId)).thenReturn(List.of(roleNames));
        SecurityContextHolder.clearContext();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users");
        request.addHeader("Authorization", "Bearer token");
        filter.doFilter(request, new MockHttpServletResponse(), mock(FilterChain.class));
        return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).toList();
    }

    @Test
    void aSupplierIsNotGrantedTheAdminRole() throws Exception {
        List<String> authorities = authenticateHolding("SUPPLIER");

        assertTrue(authorities.contains("ROLE_SUPPLIER"));
        assertFalse(authorities.contains("ROLE_ADMIN"));
        assertFalse(new RbacPolicy(false).legacyAdmin());
    }

    @Test
    void aSupplierDoesNotPassAsAnAdminInsideTheServices() throws Exception {
        authenticateHolding("SUPPLIER");

        assertFalse(SecurityUtils.isAdmin());
        assertThrows(AccessDeniedException.class, () -> SecurityUtils.requireSelfOrAdmin(UUID.randomUUID()));
        assertDoesNotThrow(() -> SecurityUtils.requireSelfOrAdmin(userId));
    }

    @Test
    void theRoleNameIsMatchedWhateverItsCase() throws Exception {
        assertFalse(authenticateHolding("supplier").contains("ROLE_ADMIN"));
    }

    @Test
    void aSupplierGivenAStaffRoleKeepsTheAdminAccessThatRoleCarries() throws Exception {
        assertTrue(authenticateHolding("SUPPLIER", "STORE_ADMIN").contains("ROLE_ADMIN"));
        assertTrue(authenticateHolding("SUPPLIER", "ADMIN").contains("ROLE_ADMIN"));
    }

    @Test
    void staffWithoutTheSupplierRoleAreUntouched() throws Exception {
        assertTrue(authenticateHolding("MARKETING").contains("ROLE_ADMIN"));
        assertTrue(authenticateHolding().contains("ROLE_ADMIN"));
        assertTrue(SecurityUtils.isAdmin());
    }

    @Test
    void aSupplierStillNeedsADashboardToken() throws Exception {
        // The audience rule is about the user type, so dropping the role must not loosen it.
        when(tokens.getAudience("token")).thenReturn("web");
        when(roles.findRoleNamesByUserId(userId)).thenReturn(List.of("SUPPLIER"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/supplier/me");
        request.addHeader("Authorization", "Bearer token");

        filter.doFilter(request, new MockHttpServletResponse(), mock(FilterChain.class));

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
