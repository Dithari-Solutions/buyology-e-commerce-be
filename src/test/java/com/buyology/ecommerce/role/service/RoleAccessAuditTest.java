package com.buyology.ecommerce.role.service;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.role.domain.*;
import com.buyology.ecommerce.role.dto.AssignPermissionToUserRequest;
import com.buyology.ecommerce.role.dto.AssignRoleToUserRequest;
import com.buyology.ecommerce.role.dto.SetRolePermissionsRequest;
import com.buyology.ecommerce.role.repository.*;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Role grants, per-account permission overrides and a role's own permissions all change what someone can
 * do on the dashboard, so each change leaves an audit event for Sentinel. A refused change leaves none.
 */
class RoleAccessAuditTest {

    private final UserRoleRepository assignments = mock(UserRoleRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final PermissionRepository permissions = mock(PermissionRepository.class);
    private final UserPermissionRepository overrides = mock(UserPermissionRepository.class);
    private final RolePermissionRepository grants = mock(RolePermissionRepository.class);
    private final AuditService audit = mock(AuditService.class);

    private final UserRoleService userRoles = new UserRoleService(assignments, users, roles, audit);
    private final UserPermissionService userPermissions = new UserPermissionService(overrides, users, permissions, audit);
    private final RoleService roleService = new RoleService(roles, permissions, grants, assignments,
            users, mock(AuthCredentialRepository.class), audit);

    private Users admin() {
        Users user = new Users();
        user.setId(UUID.randomUUID());
        user.setUserType(Users.UserType.ADMIN);
        user.setStatus("ACTIVE");
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(users.existsById(user.getId())).thenReturn(true);
        return user;
    }

    private Role role(String name, boolean system) {
        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setName(name);
        role.setIsSystem(system);
        when(roles.findById(role.getId())).thenReturn(Optional.of(role));
        when(roles.existsById(role.getId())).thenReturn(true);
        return role;
    }

    private Permission permission(String code) {
        Permission p = new Permission();
        p.setId(UUID.randomUUID());
        p.setCode(code);
        when(permissions.findById(p.getId())).thenReturn(Optional.of(p));
        when(permissions.existsById(p.getId())).thenReturn(true);
        return p;
    }

    // ── Roles on an account ──────────────────────────────────────────────────

    @Test
    void grantingARoleIsRecordedWithItsName() {
        Users target = admin();
        Role role = role("SUPERADMIN", true);
        when(assignments.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AssignRoleToUserRequest request = new AssignRoleToUserRequest();
        request.setUserId(target.getId());
        request.setRoleId(role.getId());

        assertEquals(201, userRoles.assignRoleToUser(request).getStatusCode().value());

        verify(audit).logSuccess("ADMIN_ROLE_ASSIGN", "Users", target.getId().toString(), "{\"role\":\"SUPERADMIN\"}");
    }

    @Test
    void removingARoleIsRecordedWithItsName() {
        Users target = admin();
        Role role = role("MARKETING", true);
        when(assignments.existsByIdUserIdAndIdRoleId(target.getId(), role.getId())).thenReturn(true);
        when(assignments.findRoleNamesByUserId(target.getId())).thenReturn(List.of("MARKETING", "STORE_ADMIN"));

        assertEquals(200, userRoles.removeRoleFromUser(target.getId(), role.getId()).getStatusCode().value());

        verify(audit).logSuccess("ADMIN_ROLE_REMOVE", "Users", target.getId().toString(), "{\"role\":\"MARKETING\"}");
    }

    @Test
    void aRefusedRemovalRecordsNothing() {
        Users target = admin();
        Role role = role("STORE_ADMIN", true);
        when(assignments.existsByIdUserIdAndIdRoleId(target.getId(), role.getId())).thenReturn(true);
        // An admin's last role cannot be taken away.
        when(assignments.findRoleNamesByUserId(target.getId())).thenReturn(List.of("STORE_ADMIN"));

        assertEquals(409, userRoles.removeRoleFromUser(target.getId(), role.getId()).getStatusCode().value());
        verifyNoInteractions(audit);
    }

    // ── Overrides on an account ──────────────────────────────────────────────

    @Test
    void addingAnOverrideRecordsThePermissionAndItsEffect() {
        Users target = admin();
        Permission refund = permission("order:refund");
        when(overrides.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AssignPermissionToUserRequest request = new AssignPermissionToUserRequest();
        request.setUserId(target.getId());
        request.setPermissionId(refund.getId());
        request.setEffect(UserPermission.Effect.ALLOW);

        assertEquals(201, userPermissions.assignPermissionToUser(request).getStatusCode().value());

        verify(audit).logSuccess("ADMIN_PERMISSION_CHANGE", "Users", target.getId().toString(),
                "{\"permission\":\"order:refund\",\"to\":\"ALLOW\"}");
    }

    @Test
    void removingAnOverrideRecordsWhatItWas() {
        Users target = admin();
        Permission refund = permission("order:refund");
        UserPermission deny = new UserPermission();
        deny.setId(new UserPermissionId(target.getId(), refund.getId()));
        deny.setEffect(UserPermission.Effect.DENY);
        when(overrides.existsByIdUserIdAndIdPermissionId(target.getId(), refund.getId())).thenReturn(true);
        when(overrides.findById(new UserPermissionId(target.getId(), refund.getId()))).thenReturn(Optional.of(deny));

        assertEquals(200, userPermissions.removePermissionFromUser(target.getId(), refund.getId()).getStatusCode().value());

        // Lifting a DENY gives the access back, which is why "from" matters here.
        verify(audit).logSuccess("ADMIN_PERMISSION_CHANGE", "Users", target.getId().toString(),
                "{\"permission\":\"order:refund\",\"from\":\"DENY\"}");
    }

    // ── A role's own permissions ─────────────────────────────────────────────

    private RolePermission grant(Role role, Permission permission) {
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermissionId(role.getId(), permission.getId()));
        rp.setRole(role);
        rp.setPermission(permission);
        return rp;
    }

    @Test
    void replacingARolesPermissionsRecordsTheChangeAndHowManyHoldIt() {
        Role role = role("INVENTORY_MANAGER", false);
        Permission read = permission("product:read");
        Permission delete = permission("product:delete");
        Permission refund = permission("order:refund");
        when(grants.findByIdRoleId(role.getId())).thenReturn(List.of(grant(role, read), grant(role, delete)));
        when(grants.existsByIdRoleIdAndIdPermissionId(role.getId(), read.getId())).thenReturn(true);
        when(assignments.countByIdRoleId(role.getId())).thenReturn(3L);
        SetRolePermissionsRequest request = new SetRolePermissionsRequest();
        request.setPermissionIds(List.of(read.getId(), refund.getId()));

        assertEquals(200, roleService.setRolePermissions(role.getId(), request).getStatusCode().value());

        verify(audit).logSuccess("ROLE_PERMISSION_CHANGE", "Roles", role.getId().toString(),
                "{\"role\":\"INVENTORY_MANAGER\",\"permission\":\"+order:refund,-product:delete\",\"count\":3}");
    }

    @Test
    void savingARolesPermissionsUnchangedRecordsNothing() {
        Role role = role("INVENTORY_MANAGER", false);
        Permission read = permission("product:read");
        when(grants.findByIdRoleId(role.getId())).thenReturn(List.of(grant(role, read)));
        when(grants.existsByIdRoleIdAndIdPermissionId(role.getId(), read.getId())).thenReturn(true);
        SetRolePermissionsRequest request = new SetRolePermissionsRequest();
        request.setPermissionIds(List.of(read.getId()));

        roleService.setRolePermissions(role.getId(), request);

        verifyNoInteractions(audit);
    }

    @Test
    void addingAndRemovingOnePermissionOnARoleIsRecorded() {
        Role role = role("INVENTORY_MANAGER", false);
        Permission refund = permission("order:refund");
        when(assignments.countByIdRoleId(role.getId())).thenReturn(2L);

        assertEquals(200, roleService.addPermissionToRole(role.getId(), refund.getId()).getStatusCode().value());
        verify(audit).logSuccess("ROLE_PERMISSION_CHANGE", "Roles", role.getId().toString(),
                "{\"role\":\"INVENTORY_MANAGER\",\"permission\":\"+order:refund\",\"count\":2}");

        when(grants.existsByIdRoleIdAndIdPermissionId(role.getId(), refund.getId())).thenReturn(true);
        assertEquals(200, roleService.removePermissionFromRole(role.getId(), refund.getId()).getStatusCode().value());
        verify(audit).logSuccess("ROLE_PERMISSION_CHANGE", "Roles", role.getId().toString(),
                "{\"role\":\"INVENTORY_MANAGER\",\"permission\":\"-order:refund\",\"count\":2}");
    }
}
