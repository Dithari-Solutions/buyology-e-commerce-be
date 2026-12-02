package com.buyology.ecommerce.admin.service;

import com.buyology.ecommerce.admin.dto.CreateAdminRequest;
import com.buyology.ecommerce.admin.dto.PromoteToAdminRequest;
import com.buyology.ecommerce.admin.dto.SetAdminRolesRequest;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditEvent;
import com.buyology.ecommerce.common.audit.AuditEventWriter;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.infrastructure.web.ClientIpResolver;
import com.buyology.ecommerce.role.domain.Role;
import com.buyology.ecommerce.role.domain.UserRole;
import com.buyology.ecommerce.role.domain.UserRoleId;
import com.buyology.ecommerce.role.repository.RoleRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Every change to who holds a dashboard account, and with which roles, leaves an audit event Sentinel
 * can alert on: entityType Users, entityId the target account, the role names in the details.
 */
class AdminAccessAuditTest {

    private final UUID actor = UUID.randomUUID();
    private final Object[] dependencies;
    private final AdminUserService service;

    AdminAccessAuditTest() throws Exception {
        Constructor<?> ctor = AdminUserService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        dependencies = new Object[types.length];
        for (int i = 0; i < types.length; i++) dependencies[i] = mock(types[i]);
        service = (AdminUserService) ctor.newInstance(dependencies);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actor, null, List.of(new SimpleGrantedAuthority("ROLE_SUPERADMIN"))));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private <T> T dependency(Class<T> type) {
        for (Object value : dependencies) if (type.isInstance(value)) return type.cast(value);
        throw new IllegalArgumentException(type.getName());
    }

    private AuditService audit() {
        return dependency(AuditService.class);
    }

    private Role role(String name) {
        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setName(name);
        role.setIsSystem(true);
        when(dependency(RoleRepository.class).findById(role.getId())).thenReturn(Optional.of(role));
        return role;
    }

    private Users account(Users.UserType type) {
        Users user = new Users();
        user.setId(UUID.randomUUID());
        user.setUserType(type);
        user.setStatus("ACTIVE");
        when(dependency(UserRepository.class).findById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    private UserRole held(Users user, Role role) {
        UserRole ur = new UserRole();
        ur.setId(new UserRoleId(user.getId(), role.getId()));
        ur.setUser(user);
        ur.setRole(role);
        return ur;
    }

    @Test
    void creatingAnAdminRecordsOneEventWithItsRoles() {
        Role store = role("STORE_ADMIN");
        Role marketing = role("MARKETING");
        UUID created = UUID.randomUUID();
        when(dependency(UserRepository.class).save(any(Users.class))).thenAnswer(inv -> {
            Users u = inv.getArgument(0);
            u.setId(created);
            return u;
        });
        CreateAdminRequest request = new CreateAdminRequest();
        request.setEmail("new.admin@buyology.online");
        request.setPassword("Buyology2026!");
        request.setRoleIds(List.of(store.getId(), marketing.getId()));

        assertEquals(201, service.createAdmin(request).getStatusCode().value());

        verify(audit()).logSuccess("ADMIN_CREATE", "Users", created.toString(), "{\"role\":\"MARKETING,STORE_ADMIN\"}");
        verify(audit(), never()).logSuccess(eq("ADMIN_ROLE_ASSIGN"), anyString(), anyString(), anyString());
    }

    @Test
    void promotingACustomerIsACreationFromCustomerToAdmin() {
        Users customer = account(Users.UserType.CUSTOMER);
        Role support = role("CUSTOMER_SUPPORT");
        PromoteToAdminRequest request = new PromoteToAdminRequest();
        request.setRoleIds(List.of(support.getId()));

        assertEquals(200, service.promoteToAdmin(customer.getId(), request).getStatusCode().value());

        verify(audit()).logSuccess("ADMIN_CREATE", "Users", customer.getId().toString(),
                "{\"role\":\"CUSTOMER_SUPPORT\",\"from\":\"CUSTOMER\",\"to\":\"ADMIN\"}");
    }

    @Test
    void promotingAnExistingAdminOnlyRecordsTheRolesItGained() {
        Users admin = account(Users.UserType.ADMIN);
        Role support = role("CUSTOMER_SUPPORT");
        PromoteToAdminRequest request = new PromoteToAdminRequest();
        request.setRoleIds(List.of(support.getId()));

        service.promoteToAdmin(admin.getId(), request);

        verify(audit()).logSuccess("ADMIN_ROLE_ASSIGN", "Users", admin.getId().toString(), "{\"role\":\"CUSTOMER_SUPPORT\"}");
        verify(audit(), never()).logSuccess(eq("ADMIN_CREATE"), anyString(), anyString(), anyString());
    }

    @Test
    void replacingRolesRecordsEachGrantAndEachRemovalWithTheSetBeforeAndAfter() {
        Users admin = account(Users.UserType.ADMIN);
        Role store = role("STORE_ADMIN");
        Role marketing = role("MARKETING");
        Role support = role("CUSTOMER_SUPPORT");
        UserRoleRepository userRoles = dependency(UserRoleRepository.class);
        when(userRoles.findRoleNamesByUserId(admin.getId())).thenReturn(List.of("STORE_ADMIN", "MARKETING"));
        when(userRoles.findByIdUserId(admin.getId())).thenReturn(List.of(held(admin, store), held(admin, marketing)));
        when(userRoles.existsByIdUserIdAndIdRoleId(admin.getId(), store.getId())).thenReturn(true);
        SetAdminRolesRequest request = new SetAdminRolesRequest();
        request.setRoleIds(List.of(store.getId(), support.getId()));

        assertEquals(200, service.setAdminRoles(admin.getId(), request).getStatusCode().value());

        String id = admin.getId().toString();
        String fromTo = "\"from\":\"MARKETING,STORE_ADMIN\",\"to\":\"CUSTOMER_SUPPORT,STORE_ADMIN\"}";
        verify(audit()).logSuccess("ADMIN_ROLE_ASSIGN", "Users", id, "{\"role\":\"CUSTOMER_SUPPORT\"," + fromTo);
        verify(audit()).logSuccess("ADMIN_ROLE_REMOVE", "Users", id, "{\"role\":\"MARKETING\"," + fromTo);
        // STORE_ADMIN was kept, so it is neither granted nor removed.
        verify(audit(), times(2)).logSuccess(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void savingTheSameRolesRecordsNothing() {
        Users admin = account(Users.UserType.ADMIN);
        Role store = role("STORE_ADMIN");
        UserRoleRepository userRoles = dependency(UserRoleRepository.class);
        when(userRoles.findRoleNamesByUserId(admin.getId())).thenReturn(List.of("STORE_ADMIN"));
        when(userRoles.findByIdUserId(admin.getId())).thenReturn(List.of(held(admin, store)));
        when(userRoles.existsByIdUserIdAndIdRoleId(admin.getId(), store.getId())).thenReturn(true);
        SetAdminRolesRequest request = new SetAdminRolesRequest();
        request.setRoleIds(List.of(store.getId()));

        service.setAdminRoles(admin.getId(), request);

        verifyNoInteractions(audit());
    }

    @Test
    void deletingAnAdminRecordsTheRolesItHeld() {
        Users admin = account(Users.UserType.ADMIN);
        when(dependency(UserRoleRepository.class).findRoleNamesByUserId(admin.getId()))
                .thenReturn(List.of("STORE_ADMIN", "MARKETING"));

        assertEquals(200, service.deleteAdmin(admin.getId()).getStatusCode().value());

        verify(audit()).logSuccess("ADMIN_DELETE", "Users", admin.getId().toString(), "{\"role\":\"MARKETING,STORE_ADMIN\"}");
    }

    @Test
    void aRefusedChangeRecordsNothing() {
        // Deleting yourself is refused, and a refusal changed no one's access.
        when(dependency(UserRepository.class).findById(actor)).thenReturn(Optional.of(adminWithId(actor)));
        assertEquals(409, service.deleteAdmin(actor).getStatusCode().value());
        verifyNoInteractions(audit());
    }

    private static Users adminWithId(UUID id) {
        Users user = new Users();
        user.setId(id);
        user.setUserType(Users.UserType.ADMIN);
        user.setStatus("ACTIVE");
        return user;
    }

    @Test
    void theActorIsTheSignedInSuperadmin() throws Exception {
        // The real AuditService this time, so the actor is read the way production reads it.
        AuditEventWriter writer = mock(AuditEventWriter.class);
        Constructor<?> ctor = AdminUserService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] args = dependencies.clone();
        for (int i = 0; i < types.length; i++) {
            if (types[i] == AuditService.class) args[i] = new AuditService(writer, ClientIpResolver.untrusting());
        }
        AdminUserService real = (AdminUserService) ctor.newInstance(args);
        Users admin = account(Users.UserType.ADMIN);
        when(dependency(UserRoleRepository.class).findRoleNamesByUserId(admin.getId())).thenReturn(List.of("STORE_ADMIN"));

        real.deleteAdmin(admin.getId());

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(writer).write(event.capture());
        assertEquals(actor, event.getValue().getActorId());
        assertEquals("ADMIN_DELETE", event.getValue().getAction());
        assertEquals(admin.getId().toString(), event.getValue().getEntityId());
    }

    // ── Blocking ─────────────────────────────────────────────────────────────

    private final UserRepository blockUsers = mock(UserRepository.class);
    private final UserRoleRepository blockRoles = mock(UserRoleRepository.class);
    private final AuditService blockAudit = mock(AuditService.class);
    private final AdminInactivityService inactivity = new AdminInactivityService(blockUsers,
            mock(AuthCredentialRepository.class), mock(RefreshTokenRepository.class), blockRoles, blockAudit);

    private Users blockable(Users.UserType type, String status, List<String> roles) {
        Users user = new Users();
        user.setId(UUID.randomUUID());
        user.setUserType(type);
        user.setStatus(status);
        when(blockUsers.findById(user.getId())).thenReturn(Optional.of(user));
        when(blockRoles.findRoleNamesByUserId(user.getId())).thenReturn(roles);
        return user;
    }

    @Test
    void blockingAndUnblockingAStaffAccountIsRecorded() {
        Users staff = blockable(Users.UserType.ADMIN, "ACTIVE", List.of("STORE_ADMIN"));

        assertEquals(200, inactivity.blockUser(staff.getId()).getStatusCode().value());
        verify(blockAudit).logSuccess("ADMIN_DEACTIVATE", "Users", staff.getId().toString(), "{\"role\":\"STORE_ADMIN\"}");

        assertEquals(200, inactivity.unblockUser(staff.getId()).getStatusCode().value());
        verify(blockAudit).logSuccess("ADMIN_REACTIVATE", "Users", staff.getId().toString(), "{\"role\":\"STORE_ADMIN\"}");
    }

    @Test
    void blockingASupplierIsRecordedButACustomerIsNot() {
        Users supplier = blockable(Users.UserType.ADMIN, "ACTIVE", List.of("SUPPLIER"));
        Users customer = blockable(Users.UserType.CUSTOMER, "ACTIVE", List.of());

        inactivity.blockUser(supplier.getId());
        inactivity.blockUser(customer.getId());

        verify(blockAudit).logSuccess("ADMIN_DEACTIVATE", "Users", supplier.getId().toString(), "{\"role\":\"SUPPLIER\"}");
        verify(blockAudit, never()).logSuccess(anyString(), anyString(), eq(customer.getId().toString()), anyString());
    }
}
