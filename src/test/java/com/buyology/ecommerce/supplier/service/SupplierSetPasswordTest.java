package com.buyology.ecommerce.supplier.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.AuthService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.common.utils.PasswordUtils;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.role.repository.RoleRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.supplier.domain.Supplier;
import com.buyology.ecommerce.supplier.domain.SupplierSetupToken;
import com.buyology.ecommerce.supplier.dto.SetPasswordRequest;
import com.buyology.ecommerce.supplier.dto.SupplierResponse;
import com.buyology.ecommerce.supplier.dto.SupplierUpdateRequest;
import com.buyology.ecommerce.supplier.repository.SupplierApplicationRepository;
import com.buyology.ecommerce.supplier.repository.SupplierRepository;
import com.buyology.ecommerce.supplier.repository.SupplierSetupTokenRepository;
import com.buyology.ecommerce.supplier.repository.SupplierStoreAssignmentRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * A setup link sets the password of the supplier it was issued to, and nobody else's.
 *
 * <p>It used to find the login through the supplier's contact email, which staff can edit with no
 * uniqueness check. Point that field at a superadmin's address, open the link, and the superadmin's
 * password had been replaced. The login is reached through the supplier's own user id now, and the
 * edit refuses an address that belongs to another account.
 */
class SupplierSetPasswordTest {

    private static final String GOOD_PASSWORD = "Buyology2026!";
    private static final String TOKEN = "setup-token";

    private final SupplierSetupTokenRepository tokens = mock(SupplierSetupTokenRepository.class);
    private final SupplierRepository suppliers = mock(SupplierRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final AuthService authService = mock(AuthService.class);

    private final SupplierAuthService setup =
            new SupplierAuthService(tokens, suppliers, credentials, authService);
    private final AdminSupplierService admin = new AdminSupplierService(
            mock(SupplierApplicationRepository.class), suppliers, tokens,
            mock(SupplierStoreAssignmentRepository.class), mock(UserRepository.class), credentials,
            mock(RoleRepository.class), mock(UserRoleRepository.class), mock(EmailService.class),
            mock(ContaboObjectService.class));

    private final UUID supplierId = UUID.randomUUID();
    private final UUID supplierUserId = UUID.randomUUID();
    private final Supplier supplier = new Supplier();
    private final AuthCredentials supplierLogin = credential(supplierUserId, "supplier@example.com", "LOCAL");
    private final AuthCredentials superadminLogin =
            credential(UUID.randomUUID(), "owner@example.com", "LOCAL");
    private final SupplierSetupToken setupToken = new SupplierSetupToken();

    private static AuthCredentials credential(UUID userId, String email, String provider) {
        AuthCredentials c = new AuthCredentials();
        c.setId(UUID.randomUUID());
        c.setUserId(userId);
        c.setEmail(email);
        c.setProvider(provider);
        c.setPasswordHash(PasswordUtils.hashPassword("the-password-it-started-with"));
        return c;
    }

    @BeforeEach
    void anApprovedSupplierWithAnOpenSetupLink() {
        ReflectionTestUtils.setField(supplier, "id", supplierId);
        supplier.setUserId(supplierUserId);
        supplier.setBusinessName("Acme");
        supplier.setContactEmail("supplier@example.com");
        setupToken.setSupplierId(supplierId);
        setupToken.setToken(TOKEN);
        setupToken.setUsed(false);
        setupToken.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));

        when(suppliers.findById(supplierId)).thenReturn(Optional.of(supplier));
        when(suppliers.save(any())).thenAnswer(call -> call.getArgument(0));
        when(tokens.findByTokenAndUsedFalse(TOKEN)).thenReturn(Optional.of(setupToken));
        when(tokens.findBySupplierIdAndUsedFalse(supplierId)).thenReturn(List.of(setupToken));
        when(credentials.findByUserId(supplierUserId)).thenReturn(List.of(supplierLogin));
        when(credentials.findByEmailAndProvider("supplier@example.com", "LOCAL"))
                .thenReturn(Optional.of(supplierLogin));
        when(credentials.findByEmailAndProvider("owner@example.com", "LOCAL"))
                .thenReturn(Optional.of(superadminLogin));
        when(credentials.findAllByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(credentials.findAllByEmailIgnoreCase("owner@example.com")).thenReturn(List.of(superadminLogin));
        when(authService.buildSigninResponse(any(), any()))
                .thenReturn(ApiResponse.signinSuccess("access", 60));
    }

    private ResponseEntity<ApiResponse<SignInResponse>> openTheLink() {
        SetPasswordRequest request = new SetPasswordRequest();
        request.setToken(TOKEN);
        request.setPassword(GOOD_PASSWORD);
        request.setConfirmedPassword(GOOD_PASSWORD);
        return setup.setPassword(request, new MockHttpServletRequest());
    }

    private ResponseEntity<ApiResponse<SupplierResponse>> changeContactEmailTo(String email) {
        SupplierUpdateRequest request = new SupplierUpdateRequest();
        request.setContactEmail(email);
        return admin.updateSupplier(supplierId, request);
    }

    @Test
    void theLinkSetsThePasswordOfTheSuppliersOwnLogin() {
        assertEquals(200, openTheLink().getStatusCode().value());

        assertTrue(PasswordUtils.verifyPassword(GOOD_PASSWORD, supplierLogin.getPasswordHash()));
        assertTrue(setupToken.getUsed());
    }

    @Test
    void aContactEmailPointedAtAnotherAccountDoesNotReachThatAccount() {
        // The attack: the contact email now names the superadmin. Written straight onto the row, as
        // any data already edited before this guard existed would be.
        supplier.setContactEmail("owner@example.com");

        openTheLink();

        assertFalse(PasswordUtils.verifyPassword(GOOD_PASSWORD, superadminLogin.getPasswordHash()),
                "the superadmin's password must not change");
        assertTrue(PasswordUtils.verifyPassword(GOOD_PASSWORD, supplierLogin.getPasswordHash()));
        verify(credentials, never()).save(superadminLogin);
    }

    @Test
    void aSocialLoginOnTheSameUserIsNotGivenThePassword() {
        AuthCredentials google = credential(supplierUserId, "supplier@example.com", "GOOGLE");
        when(credentials.findByUserId(supplierUserId)).thenReturn(List.of(google, supplierLogin));

        openTheLink();

        assertFalse(PasswordUtils.verifyPassword(GOOD_PASSWORD, google.getPasswordHash()));
        assertTrue(PasswordUtils.verifyPassword(GOOD_PASSWORD, supplierLogin.getPasswordHash()));
    }

    @Test
    void theContactEmailCannotBeSetToAnAddressAnotherAccountSignsInWith() {
        assertEquals(409, changeContactEmailTo("owner@example.com").getStatusCode().value());

        assertEquals("supplier@example.com", supplier.getContactEmail());
        verify(suppliers, never()).save(any());
    }

    @Test
    void theCheckIgnoresCaseAndSpacesAroundTheAddress() {
        when(credentials.findAllByEmailIgnoreCase("OWNER@example.com")).thenReturn(List.of(superadminLogin));

        assertEquals(409, changeContactEmailTo("  OWNER@example.com ").getStatusCode().value());
    }

    @Test
    void changingTheContactEmailRetiresTheLinkSentToTheOldAddress() {
        assertEquals(200, changeContactEmailTo("new-contact@example.com").getStatusCode().value());

        assertEquals("new-contact@example.com", supplier.getContactEmail());
        assertTrue(setupToken.getUsed(), "an unused link must not outlive the address it was sent to");
        verify(tokens).save(setupToken);
    }

    @Test
    void savingTheSameEmailAgainChangesNothing() {
        // The edit form sends every field. An untouched email must not cost the supplier their link,
        // or trip over a colliding social login from before this check.
        when(credentials.findAllByEmailIgnoreCase("Supplier@Example.com")).thenReturn(List.of(superadminLogin));

        assertEquals(200, changeContactEmailTo("Supplier@Example.com").getStatusCode().value());

        assertFalse(setupToken.getUsed());
        verify(tokens, never()).save(any());
    }

    @Test
    void theSuppliersOwnLoginDoesNotCountAsAnotherAccount() {
        when(credentials.findAllByEmailIgnoreCase("alias@example.com"))
                .thenReturn(List.of(credential(supplierUserId, "alias@example.com", "GOOGLE")));

        assertEquals(200, changeContactEmailTo("alias@example.com").getStatusCode().value());
    }
}
