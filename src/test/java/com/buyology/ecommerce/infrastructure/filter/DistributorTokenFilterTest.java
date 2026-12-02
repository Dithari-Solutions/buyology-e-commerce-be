package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A distributor member's token: valid with audience "distributor" only, and then worth ROLE_DISTRIBUTOR and
 * nothing else: no ROLE_ADMIN from its user type, no permission code, even one granted to its role by mistake.
 */
class DistributorTokenFilterTest {

    private final TokenService tokens = mock(TokenService.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final RolePermissionRepository grants = mock(RolePermissionRepository.class);
    private final UserPermissionRepository overrides = mock(UserPermissionRepository.class);
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, credentials, users, roles, grants, overrides);
    private final UUID userId = UUID.randomUUID();
    private final UUID roleId = UUID.randomUUID();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private Authentication authenticate(String audience, List<String> roleNames) throws Exception {
        UUID credentialId = UUID.randomUUID();
        AuthCredentials login = new AuthCredentials();
        login.setId(credentialId);
        login.setUserId(userId);
        login.setIsActive(true);
        Users user = new Users();
        user.setId(userId);
        user.setUserType(Users.UserType.ADMIN);
        user.setStatus("ACTIVE");
        when(tokens.validateAccessToken("t")).thenReturn(true);
        when(tokens.getAuthCredentialId("t")).thenReturn(credentialId);
        when(tokens.getAudience("t")).thenReturn(audience);
        when(credentials.findById(credentialId)).thenReturn(Optional.of(login));
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(roles.findRoleNamesByUserId(userId)).thenReturn(roleNames);
        when(roles.findRoleIdsByUserId(userId)).thenReturn(List.of(roleId));
        when(grants.findPermissionCodesByRoleIds(List.of(roleId))).thenReturn(List.of("order:read", "distributor:manage"));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/distributor/session");
        request.addHeader("Authorization", "Bearer t");
        SecurityContextHolder.clearContext();
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void aMemberWithTheDistributorAudienceIsOnlyADistributor() throws Exception {
        Authentication auth = authenticate("distributor", List.of("DISTRIBUTOR"));
        assertThat(auth).isNotNull();
        assertThat(auth.getPrincipal()).isEqualTo(userId);
        assertThat(auth.getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_DISTRIBUTOR");
        verify(overrides, never()).findWithPermissionByUserId(userId);
    }

    @Test
    void aMemberWithTheStaffAudienceIsNobody() throws Exception {
        assertThat(authenticate("dashboard", List.of("DISTRIBUTOR"))).isNull();
        assertThat(authenticate("web", List.of("DISTRIBUTOR"))).isNull();
    }

    @Test
    void staffWithTheDistributorAudienceIsNobody() throws Exception {
        assertThat(authenticate("distributor", List.of("ADMIN"))).isNull();
        // And staff are unchanged with their own audience.
        Authentication staff = authenticate("dashboard", List.of("ADMIN"));
        assertThat(staff.getAuthorities()).extracting(GrantedAuthority::getAuthority).contains("ROLE_ADMIN", "order:read");
    }
}
