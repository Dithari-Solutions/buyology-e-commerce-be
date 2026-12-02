package com.buyology.ecommerce.supplier.service;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.role.repository.RoleRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.supplier.domain.Supplier;
import com.buyology.ecommerce.supplier.domain.SupplierApplication;
import com.buyology.ecommerce.supplier.domain.SupplierApplication.ApplicationStatus;
import com.buyology.ecommerce.supplier.dto.SupplierResponse;
import com.buyology.ecommerce.supplier.repository.SupplierApplicationRepository;
import com.buyology.ecommerce.supplier.repository.SupplierRepository;
import com.buyology.ecommerce.supplier.repository.SupplierSetupTokenRepository;
import com.buyology.ecommerce.supplier.repository.SupplierStoreAssignmentRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A supplier is a privileged account with two-factor sign-in, and only a SUPERADMIN can reset it, through
 * {@code POST /api/admin/users/{userId}/mfa/reset}. That takes the supplier's {@code users.id}, so every
 * supplier view the dashboard loads must carry it.
 */
class SupplierAccountIdTest {

    private final SupplierApplicationRepository applications = mock(SupplierApplicationRepository.class);
    private final SupplierRepository suppliers = mock(SupplierRepository.class);
    private final AdminSupplierService service = new AdminSupplierService(applications, suppliers,
            mock(SupplierSetupTokenRepository.class), mock(SupplierStoreAssignmentRepository.class),
            mock(UserRepository.class), mock(AuthCredentialRepository.class), mock(RoleRepository.class),
            mock(UserRoleRepository.class), mock(EmailService.class), mock(ContaboObjectService.class));
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    private final UUID applicationId = UUID.randomUUID();
    private final UUID supplierId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private SupplierApplication application(ApplicationStatus status) {
        SupplierApplication app = new SupplierApplication();
        ReflectionTestUtils.setField(app, "id", applicationId);
        app.setStatus(status);
        when(applications.findByIdAndDeletedAtIsNull(applicationId)).thenReturn(Optional.of(app));
        return app;
    }

    private Supplier approvedSupplier() {
        Supplier supplier = new Supplier();
        ReflectionTestUtils.setField(supplier, "id", supplierId);
        supplier.setApplicationId(applicationId);
        supplier.setUserId(userId);
        when(suppliers.findByApplicationId(applicationId)).thenReturn(Optional.of(supplier));
        return supplier;
    }

    @Test
    void theSupplierDetailCarriesTheAccountTheResetTakes() {
        JsonNode detail = json.valueToTree(SupplierResponse.from(approvedSupplier()));

        assertEquals(userId.toString(), detail.get("userId").asText());
        assertEquals(supplierId.toString(), detail.get("id").asText());
    }

    @Test
    void anApprovedApplicationCarriesItToo() {
        application(ApplicationStatus.APPROVED);
        approvedSupplier();

        JsonNode body = json.valueToTree(service.getApplication(applicationId).getBody().getData());

        assertEquals(userId.toString(), body.get("userId").asText());
        assertEquals(supplierId.toString(), body.get("supplierId").asText());
    }

    @Test
    void anApplicationNotYetApprovedHasNoAccount() {
        application(ApplicationStatus.PENDING);
        when(suppliers.findByApplicationId(applicationId)).thenReturn(Optional.empty());

        JsonNode body = json.valueToTree(service.getApplication(applicationId).getBody().getData());

        assertTrue(body.has("userId"), "the field is always there");
        assertTrue(body.get("userId").isNull());
    }

    @Test
    void theApplicationListCarriesItForEveryApprovedRow() {
        SupplierApplication app = application(ApplicationStatus.APPROVED);
        approvedSupplier();
        when(applications.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(app)));

        var page = service.listApplications(null, PageRequest.of(0, 20));

        assertEquals(userId, page.getContent().get(0).getUserId());
    }
}
