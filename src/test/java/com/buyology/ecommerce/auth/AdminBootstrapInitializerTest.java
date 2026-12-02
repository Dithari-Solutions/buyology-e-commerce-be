package com.buyology.ecommerce.auth;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.utils.PasswordUtils;
import com.buyology.ecommerce.role.domain.Role;
import com.buyology.ecommerce.role.repository.RoleRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The bootstrap account exists to break a chicken-and-egg on an empty database, and for nothing else.
 *
 * <p>Deleting an admin rewrites the credential's email, so the old "does this email already exist"
 * check saw nothing and put a removed bootstrap superadmin back on the next restart, with the known
 * password from the environment and no second factor. Whether any superadmin exists is the question
 * that actually separates a fresh database from a live one.
 */
class AdminBootstrapInitializerTest {

    private static final String EMAIL = "bootstrap@example.com";
    private static final String PASSWORD = "Bootstrap2026!";

    private final UserRepository users = mock(UserRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final UserRoleRepository userRoles = mock(UserRoleRepository.class);
    private final AdminBootstrapInitializer initializer =
            new AdminBootstrapInitializer(users, credentials, roles, userRoles);

    @BeforeEach
    void aDatabaseWithNoAdminsYet() {
        when(users.save(any())).thenAnswer(call -> {
            Users user = call.getArgument(0);
            user.setId(UUID.randomUUID());
            return user;
        });
        Role superadmin = new Role();
        superadmin.setId(UUID.randomUUID());
        superadmin.setName("SUPERADMIN");
        when(roles.findByName("SUPERADMIN")).thenReturn(Optional.of(superadmin));
        when(credentials.findByEmailAndProvider(EMAIL, "LOCAL")).thenReturn(Optional.empty());
        when(userRoles.findUserIdsByRoleName("SUPERADMIN")).thenReturn(List.of());
    }

    private void configured(String email, String password) {
        ReflectionTestUtils.setField(initializer, "bootstrapEmail", email);
        ReflectionTestUtils.setField(initializer, "bootstrapPassword", password);
        ReflectionTestUtils.setField(initializer, "firstName", "Super");
        ReflectionTestUtils.setField(initializer, "lastName", "Admin");
    }

    private void run() {
        initializer.run(new DefaultApplicationArguments());
    }

    private void assertNothingWasCreated() {
        verify(users, never()).save(any());
        verify(credentials, never()).save(any());
        verify(userRoles, never()).save(any());
    }

    @Test
    void aFreshDatabaseStillGetsItsFirstSuperadmin() {
        configured(EMAIL, PASSWORD);

        run();

        ArgumentCaptor<AuthCredentials> created = ArgumentCaptor.forClass(AuthCredentials.class);
        verify(credentials).save(created.capture());
        assertEquals(EMAIL, created.getValue().getEmail());
        assertTrue(PasswordUtils.verifyPassword(PASSWORD, created.getValue().getPasswordHash()));
        verify(userRoles).save(any());
    }

    @Test
    void aDeletedBootstrapAdminStaysDeletedWhileAnotherSuperadminExists() {
        // deleteAdmin renamed the credential, so the email lookup finds nothing. Someone else holds
        // SUPERADMIN, which is what stops the account being put back.
        configured(EMAIL, PASSWORD);
        when(userRoles.findUserIdsByRoleName("SUPERADMIN")).thenReturn(List.of(UUID.randomUUID()));

        run();

        assertNothingWasCreated();
    }

    @Test
    void anExistingBootstrapAccountIsLeftAlone() {
        configured(EMAIL, PASSWORD);
        when(credentials.findByEmailAndProvider(EMAIL, "LOCAL")).thenReturn(Optional.of(new AuthCredentials()));

        run();

        assertNothingWasCreated();
    }

    @Test
    void aMissingOrBlankSecretNeverCreatesAnAccount() {
        // compose passes unset secrets through as empty strings, and a blank password must not become
        // an account anyone can sign in to.
        for (String[] pair : new String[][]{
                {"", ""}, {EMAIL, ""}, {EMAIL, "   "}, {"", PASSWORD}, {"  ", PASSWORD},
                {null, null}, {EMAIL, null}, {null, PASSWORD}}) {
            configured(pair[0], pair[1]);
            run();
        }

        assertNothingWasCreated();
    }
}
