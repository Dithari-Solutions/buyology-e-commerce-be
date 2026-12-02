package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.admin.controller.AdminUserController;
import com.buyology.ecommerce.auth.controller.MfaController;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.common.exception.GlobalExceptionHandler;
import com.buyology.ecommerce.notification.controller.PushTokenController;
import com.buyology.ecommerce.order.controller.AdminOrderController;
import com.buyology.ecommerce.payment.controller.PaymentController;
import com.buyology.ecommerce.payout.controller.SupplierPortalPayoutController;
import com.buyology.ecommerce.product.controller.AdminGlobalSpecController;
import com.buyology.ecommerce.product.controller.AdminSpecCodeController;
import com.buyology.ecommerce.product.controller.BrandController;
import com.buyology.ecommerce.product.controller.ProductCategoryController;
import com.buyology.ecommerce.role.AccountAccess;
import com.buyology.ecommerce.role.RbacPolicy;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.supplier.controller.SupplierAnalyticsController;
import com.buyology.ecommerce.supplier.controller.SupplierOrderController;
import com.buyology.ecommerce.supplier.controller.SupplierPortalController;
import com.buyology.ecommerce.supplier.controller.SupplierRefundController;
import com.buyology.ecommerce.supplier.domain.Supplier;
import com.buyology.ecommerce.supplier.repository.SupplierRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * What an approved supplier can reach, proved through the real filter chain and real method security.
 *
 * <p>Approval creates a {@code user_type = ADMIN} account, and the JWT filter used to grant every such
 * account {@code ROLE_ADMIN}, so an outside company's token passed {@code legacyAdmin()} on hundreds of
 * routes: customers, orders, refunds, wallets. The limits suppliers saw existed only in the dashboard.
 *
 * <p>Both halves matter. The refusals prove the hole is shut. {@link #portalCalls()} is every request
 * the dashboard's supplier portal makes, traced page by page from the dashboard source, including the
 * product form's lookups under {@code /api/admin}, and proves the shutting did not lock a real supplier
 * out of anything. Only the services and repositories are mocked here.
 */
class SupplierAccessTest {

    private static final String SUPPLIER = "supplier-token";
    private static final String STAFF = "store-admin-token";
    private static final String SUPERADMIN = "superadmin-token";

    private static final UUID ANY_ID = UUID.randomUUID();
    private static final UUID SUPPLIER_CREDENTIAL = UUID.randomUUID();
    private static final UUID SOMEONE_ELSES_CREDENTIAL = UUID.randomUUID();

    /** The starter set in RoleDataInitializer: what a SUPPLIER role row holds in production. */
    private static final List<String> SUPPLIER_PERMISSIONS = List.of(
            "supplier:product:create", "supplier:product:read", "supplier:product:update",
            "supplier:analytics:read", "supplier:store:read");

    @Configuration(proxyBeanMethods = false)
    static class Repositories {
        final TokenService tokens = mock(TokenService.class);
        final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        final UserRepository users = mock(UserRepository.class);
        final UserRoleRepository roles = mock(UserRoleRepository.class);
        final RolePermissionRepository grants = mock(RolePermissionRepository.class);
        final SupplierRepository suppliers = mock(SupplierRepository.class);

        Repositories() {
            account(SUPPLIER, SUPPLIER_CREDENTIAL, List.of("SUPPLIER"), SUPPLIER_PERMISSIONS);
            account(STAFF, UUID.randomUUID(), List.of("STORE_ADMIN"), List.of());
            account(SUPERADMIN, UUID.randomUUID(), List.of("SUPERADMIN"), List.of());

            AuthCredentials someoneElse = new AuthCredentials();
            someoneElse.setId(SOMEONE_ELSES_CREDENTIAL);
            someoneElse.setUserId(UUID.randomUUID());
            when(credentials.findById(SOMEONE_ELSES_CREDENTIAL)).thenReturn(Optional.of(someoneElse));
            when(suppliers.findByUserId(any())).thenReturn(Optional.of(new Supplier()));
        }

        private void account(String token, UUID credentialId, List<String> roleNames, List<String> permissions) {
            UUID userId = UUID.randomUUID();
            UUID roleId = UUID.randomUUID();
            AuthCredentials credential = new AuthCredentials();
            credential.setId(credentialId);
            credential.setUserId(userId);
            credential.setIsActive(true);
            Users user = new Users();
            user.setId(userId);
            user.setUserType(Users.UserType.ADMIN);
            user.setStatus("ACTIVE");
            when(tokens.validateAccessToken(token)).thenReturn(true);
            when(tokens.getAuthCredentialId(token)).thenReturn(credentialId);
            when(tokens.getAudience(token)).thenReturn("dashboard");
            when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
            when(users.findById(userId)).thenReturn(Optional.of(user));
            when(roles.findRoleNamesByUserId(userId)).thenReturn(roleNames);
            when(roles.findRoleIdsByUserId(userId)).thenReturn(List.of(roleId));
            when(grants.findPermissionCodesByRoleIds(List.of(roleId))).thenReturn(permissions);
        }

        @Bean TokenService tokenService() { return tokens; }
        @Bean AuthCredentialRepository authCredentialRepository() { return credentials; }
        @Bean UserRepository userRepository() { return users; }
        @Bean UserRoleRepository userRoleRepository() { return roles; }
        @Bean RolePermissionRepository rolePermissionRepository() { return grants; }
        @Bean UserPermissionRepository userPermissionRepository() { return mock(UserPermissionRepository.class); }
        @Bean SupplierRepository supplierRepository() { return suppliers; }
        @Bean AccountAccess accountAccess() { return new AccountAccess(credentials); }
    }

    /** Every controller the portal touches and every one it must not, built on mocks. */
    private static final List<Class<?>> CONTROLLERS = List.of(
            AdminUserController.class, AdminOrderController.class, PaymentController.class,
            AdminGlobalSpecController.class, AdminSpecCodeController.class, BrandController.class,
            ProductCategoryController.class, SupplierPortalController.class, SupplierOrderController.class,
            SupplierRefundController.class, SupplierAnalyticsController.class,
            SupplierPortalPayoutController.class, PushTokenController.class, MfaController.class);

    private WebApplicationContextRunner app(boolean strictPermissions) {
        WebApplicationContextRunner runner = new WebApplicationContextRunner()
                .withUserConfiguration(Repositories.class, SecurityConfig.class)
                .withConfiguration(AutoConfigurations.of(
                        JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                        SecurityAutoConfiguration.class))
                .withBean("rbacPolicy", RbacPolicy.class, () -> new RbacPolicy(strictPermissions))
                .withBean(GlobalExceptionHandler.class)
                .withPropertyValues("app.cors.allowed-origins=https://dashboard.buyology.online");
        for (Class<?> controller : CONTROLLERS) {
            runner = register(runner, controller);
        }
        return runner;
    }

    private static <T> WebApplicationContextRunner register(WebApplicationContextRunner runner, Class<T> type) {
        return runner.withBean(type, () -> onMocks(type));
    }

    /** The controller with every collaborator mocked, except the supplier lookup it needs to answer at all. */
    @SuppressWarnings("unchecked")
    private static <T> T onMocks(Class<T> type) {
        Constructor<?> constructor = Arrays.stream(type.getConstructors())
                .max(Comparator.comparingInt(Constructor::getParameterCount)).orElseThrow();
        Object[] arguments = Arrays.stream(constructor.getParameterTypes()).map(parameter -> {
            if (parameter == ObjectMapper.class) return new ObjectMapper();
            if (parameter == SupplierRepository.class) {
                SupplierRepository suppliers = mock(SupplierRepository.class);
                when(suppliers.findByUserId(any())).thenReturn(Optional.of(new Supplier()));
                return suppliers;
            }
            return mock(parameter);
        }).toArray();
        try {
            return (T) constructor.newInstance(arguments);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private interface Check {
        void against(MockMvc mvc) throws Exception;
    }

    private void with(boolean strictPermissions, Check check) {
        app(strictPermissions).run(context -> {
            assertNull(context.getStartupFailure());
            MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                    .build();
            check.against(mvc);
        });
    }

    private static MockHttpServletResponse call(MockMvc mvc, String token, MockHttpServletRequestBuilder request)
            throws Exception {
        return mvc.perform(request
                        .header("Authorization", "Bearer " + token)
                        .header("X-Client-Type", "dashboard"))
                .andReturn().getResponse();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** Traced from src/pages/SupplierPortal, NewProduct in supplierMode, the header and the profile page. */
    private static Map<String, MockHttpServletRequestBuilder> portalCalls() {
        return Map.ofEntries(
                // My products, product detail, trash
                Map.entry("my products", get("/api/supplier/products?supplierStatus=APPROVED")),
                Map.entry("product detail", get("/api/supplier/products/" + ANY_ID + "?lang=EN")),
                Map.entry("change requests", get("/api/supplier/product-changes?size=50")),
                Map.entry("trash", get("/api/supplier/products/trash?size=50")),
                Map.entry("restore", post("/api/supplier/products/" + ANY_ID + "/restore")),
                Map.entry("delete", delete("/api/supplier/products/" + ANY_ID)),
                Map.entry("request edit", json(patch("/api/supplier/products/" + ANY_ID + "/request-edit"), "{}")),
                // New product: its submit, and the lookups that fill the form
                Map.entry("assigned stores", get("/api/supplier/stores")),
                Map.entry("new product", multipart("/api/supplier/products/full")
                        .file(new MockMultipartFile("request", "", "application/json",
                                "{}".getBytes(StandardCharsets.UTF_8)))
                        .part(new MockPart("storeId", ANY_ID.toString().getBytes(StandardCharsets.UTF_8)))
                        .part(new MockPart("storePrice", "10".getBytes(StandardCharsets.UTF_8)))),
                Map.entry("brands", get("/api/brand")),
                Map.entry("categories", get("/api/category?lang=EN")),
                Map.entry("spec library", get("/api/admin/specs")),
                Map.entry("spec codes", get("/api/admin/spec-codes")),
                // Orders, refunds
                Map.entry("orders", get("/api/supplier/orders?page=0&size=20")),
                Map.entry("order status", patch("/api/supplier/orders/" + ANY_ID + "/status?status=IN_COURIER")),
                Map.entry("refunds", get("/api/supplier/refunds?page=0&size=20")),
                // Analytics
                Map.entry("analytics summary", get("/api/supplier/analytics/summary")),
                Map.entry("revenue", get("/api/supplier/analytics/revenue?period=MONTHLY")),
                Map.entry("revenue export", post("/api/supplier/analytics/revenue/export?format=CSV&period=MONTHLY")),
                // Reviews
                Map.entry("reviews", get("/api/supplier/reviews?size=50")),
                Map.entry("reviews summary", get("/api/supplier/reviews/summary")),
                // Account
                Map.entry("freeze", post("/api/supplier/account/freeze")),
                Map.entry("unfreeze", post("/api/supplier/account/unfreeze")),
                Map.entry("delete account", delete("/api/supplier/account")),
                // Payouts
                Map.entry("payout eligibility", get("/api/supplier/payouts/eligibility")),
                Map.entry("payout history", get("/api/supplier/payouts/requests?page=0&size=20")),
                Map.entry("payout account", get("/api/supplier/payouts/account")),
                Map.entry("save payout account", json(put("/api/supplier/payouts/account"), "{\"legalName\":\"Acme\"}")),
                Map.entry("request payout", post("/api/supplier/payouts/requests")),
                // The shell around every page, and the profile page
                Map.entry("bell count", get("/api/v1/notifications/unread-count")),
                Map.entry("bell history", get("/api/v1/notifications/history")),
                Map.entry("own supplier record", get("/api/supplier/me")),
                Map.entry("own account record", get("/api/admin/users/" + SUPPLIER_CREDENTIAL)),
                Map.entry("two-factor status", get("/auth/mfa/status")));
    }

    /** Reached the handler: not refused, and not stopped earlier by a bad request in this table. */
    private static void assertReachedTheHandler(String name, MockHttpServletResponse response) {
        List<Integer> stopped = List.of(400, 401, 403, 404, 405, 415);
        assertFalse(stopped.contains(response.getStatus()),
                name + " answered " + response.getStatus() + ": " + response.getErrorMessage());
    }

    @Test
    void everyCallTheSupplierPortalMakesStillWorks() {
        with(false, mvc -> {
            List<String> broken = new ArrayList<>();
            for (var entry : portalCalls().entrySet()) {
                int status = call(mvc, SUPPLIER, entry.getValue()).getStatus();
                if (List.of(400, 401, 403, 404, 405, 415).contains(status)) {
                    broken.add(entry.getKey() + " -> " + status);
                }
            }
            assertEquals(List.of(), broken);
        });
    }

    @Test
    void thePortalDoesNotDependOnTheLegacyFallback() {
        // Turning strict permissions on must not be the thing that breaks suppliers.
        with(true, mvc -> {
            for (var entry : portalCalls().entrySet()) {
                assertReachedTheHandler(entry.getKey(), call(mvc, SUPPLIER, entry.getValue()));
            }
        });
    }

    private static void assertRefused(String name, MockHttpServletResponse response) throws Exception {
        assertEquals(403, response.getStatus(), name);
        // The dashboard reads an EMPTY 403 as "your session lapsed" and refreshes. A permission refusal
        // has to carry its JSON body, or a supplier's page would loop on /auth/refresh.
        assertTrue(response.getContentAsString().contains("do not have permission"), name);
    }

    @Test
    void aSupplierCannotReachTheAdminApi() {
        with(false, mvc -> {
            assertRefused("list users", call(mvc, SUPPLIER, get("/api/admin/users")));
            assertRefused("list orders", call(mvc, SUPPLIER, get("/api/admin/orders")));
            assertRefused("pay a refund", call(mvc, SUPPLIER, json(post("/api/payments/refunds"),
                    "{\"transactionId\":\"" + ANY_ID + "\",\"amount\":10}")));
            assertRefused("block a user", call(mvc, SUPPLIER, patch("/api/admin/users/" + ANY_ID + "/block")));
            assertRefused("trigger inactivity block", call(mvc, SUPPLIER, post("/api/admin/users/block-inactive")));
        });
    }

    @Test
    void aSupplierCanReadTheirOwnAccountRecordButNoOneElses() {
        with(false, mvc -> {
            assertReachedTheHandler("own", call(mvc, SUPPLIER, get("/api/admin/users/" + SUPPLIER_CREDENTIAL)));
            assertRefused("someone else's", call(mvc, SUPPLIER, get("/api/admin/users/" + SOMEONE_ELSES_CREDENTIAL)));
            assertRefused("unknown", call(mvc, SUPPLIER, get("/api/admin/users/" + UUID.randomUUID())));
        });
    }

    @Test
    void theSpecLookupsAreReadOnlyForSuppliers() {
        with(false, mvc -> {
            assertRefused("delete group", call(mvc, SUPPLIER, delete("/api/admin/specs/" + ANY_ID)));
            assertRefused("delete option", call(mvc, SUPPLIER, delete("/api/admin/specs/options/" + ANY_ID)));
            assertRefused("delete code", call(mvc, SUPPLIER, delete("/api/admin/spec-codes/" + ANY_ID)));
        });
    }

    @Test
    void staffAndSuperadminsKeepTheAccessTheyHadUntilStrictPermissionsIsTurnedOn() {
        with(false, mvc -> {
            for (String token : List.of(STAFF, SUPERADMIN)) {
                assertReachedTheHandler(token, call(mvc, token, get("/api/admin/users")));
                assertReachedTheHandler(token, call(mvc, token, get("/api/admin/orders")));
            }
        });
        with(true, mvc -> {
            assertRefused("staff, strict", call(mvc, STAFF, get("/api/admin/users")));
            assertReachedTheHandler("superadmin, strict", call(mvc, SUPERADMIN, get("/api/admin/users")));
        });
    }
}
