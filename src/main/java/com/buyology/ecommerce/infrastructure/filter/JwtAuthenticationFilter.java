package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.monitor.MonitorAuthentication;
import com.buyology.ecommerce.role.PrivilegedAccounts;
import com.buyology.ecommerce.role.domain.UserPermission;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Validates the JWT Bearer token on each request and populates the SecurityContext with:
 * - ROLE_<USER_TYPE>   (e.g. ROLE_ADMIN, ROLE_CUSTOMER) derived from Users.userType, except that
 *                      custom-role staff and suppliers do not get ROLE_ADMIN from their user type
 * - ROLE_<ROLE_NAME>   for every role assigned in user_roles (e.g. ROLE_SUPERADMIN, ROLE_COURIER_ADMIN)
 * - <permission:code>  for every permission that role grants (e.g. courier:read)
 * Direct user-level DENY overrides remove a permission; ALLOW overrides add one.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final TokenService tokenService;
    private final AuthCredentialRepository authCredentialRepository;
    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final UserPermissionRepository userPermissionRepository;

    public JwtAuthenticationFilter(
            TokenService tokenService,
            AuthCredentialRepository authCredentialRepository,
            UserRepository userRepository,
            UserRoleRepository userRoleRepository,
            RolePermissionRepository rolePermissionRepository,
            UserPermissionRepository userPermissionRepository) {
        this.tokenService = tokenService;
        this.authCredentialRepository = authCredentialRepository;
        this.userRepository = userRepository;
        this.userRoleRepository = userRoleRepository;
        this.rolePermissionRepository = rolePermissionRepository;
        this.userPermissionRepository = userPermissionRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        // Sentinel's collector, already recognised by MonitorTokenFilter. Its token is not a JWT: parsing
        // it would only add a failed-validation warning to the log on every scrape.
        if (SecurityContextHolder.getContext().getAuthentication() instanceof MonitorAuthentication) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(7);
        if (!tokenService.validateAccessToken(token)) {
            filterChain.doFilter(request, response);
            return;
        }

        UUID authCredentialsId = tokenService.getAuthCredentialId(token);
        if (authCredentialsId == null) {
            filterChain.doFilter(request, response);
            return;
        }

        AuthCredentials credentials = authCredentialRepository.findById(authCredentialsId).orElse(null);
        if (credentials == null || !Boolean.TRUE.equals(credentials.getIsActive())) {
            filterChain.doFilter(request, response);
            return;
        }

        // A password reset bumps the login's version, which ends the access tokens issued before it
        // rather than leaving them usable for the rest of their hour.
        if (tokenService.getTokenVersion(token) != credentials.getTokenVersion()) {
            filterChain.doFilter(request, response);
            return;
        }

        UUID userId = credentials.getUserId();

        // Reject suspended users — their tokens are structurally valid but the account is blocked
        var userOpt = userRepository.findById(userId);
        if (userOpt.isEmpty() || "SUSPENDED".equals(userOpt.get().getStatus())) {
            filterChain.doFilter(request, response);
            return;
        }

        List<SimpleGrantedAuthority> authorities = new ArrayList<>();

        // A custom role must restrict access even while legacy ADMIN compatibility is enabled.
        // Re-read assignments on every request so grants and revocations apply to existing tokens.
        boolean customRoleAccount = !userRoleRepository.findCustomRoleNamesByUserId(userId).isEmpty();
        List<String> roleNames = userRoleRepository.findRoleNamesByUserId(userId);

        // Approval makes a supplier a user-type ADMIN account, but a supplier is an outside company.
        // Their access is their SUPPLIER role and its permissions, and stops there.
        boolean supplierOnly = PrivilegedAccounts.isSupplierOnly(roleNames);
        // A distributor team member is the same kind of account: ROLE_DISTRIBUTOR and nothing else.
        boolean distributorOnly = PrivilegedAccounts.isDistributorOnly(roleNames);

        // 1. Add ROLE_ authority based on UserType (ADMIN / CUSTOMER)
        boolean permissionBasedAccount = customRoleAccount || supplierOnly || distributorOnly;
        if (userOpt.get().getUserType() != null
                && !(permissionBasedAccount && userOpt.get().getUserType() == com.buyology.ecommerce.user.domain.Users.UserType.ADMIN)) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + userOpt.get().getUserType().name()));
        }

        // 2. Add ROLE_ authorities from assigned roles + collect role IDs for permission lookup
        List<UUID> roleIds = userRoleRepository.findRoleIdsByUserId(userId);

        // Enforce: privileged-account tokens are only valid with audience "dashboard", and a distributor
        // member's only with audience "distributor", so neither kind of session can stand in for the other.
        if (PrivilegedAccounts.isPrivileged(userOpt.get().getUserType(), roleNames)) {
            String audience = tokenService.getAudience(token);
            String required = distributorOnly ? "distributor" : "dashboard";
            if (!required.equals(audience)) {
                filterChain.doFilter(request, response);
                return;
            }
        }

        roleNames.stream()
                .filter(name -> !customRoleAccount || !"ADMIN".equalsIgnoreCase(name))
                .forEach(name -> authorities.add(new SimpleGrantedAuthority("ROLE_" + name)));

        // 3. Add permission codes derived from roles. Never for a distributor member: the DISTRIBUTOR role is
        // meant to carry none, and a code granted to it by mistake in the console must not open staff endpoints.
        if (!roleIds.isEmpty() && !distributorOnly) {
            rolePermissionRepository.findPermissionCodesByRoleIds(roleIds)
                    .forEach(code -> authorities.add(new SimpleGrantedAuthority(code)));
        }

        // 4. Apply direct user-level permission overrides (ALLOW adds, DENY removes); none for distributor members.
        (distributorOnly ? java.util.List.<UserPermission>of() : userPermissionRepository.findWithPermissionByUserId(userId)).forEach(up -> {
            String code = up.getPermission().getCode();
            if (up.getEffect() == UserPermission.Effect.DENY) {
                authorities.removeIf(a -> a.getAuthority().equals(code));
            } else {
                SimpleGrantedAuthority grant = new SimpleGrantedAuthority(code);
                if (!authorities.contains(grant)) {
                    authorities.add(grant);
                }
            }
        });

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(userId, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        filterChain.doFilter(request, response);
    }
}
