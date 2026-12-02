package com.buyology.ecommerce.distributor.web;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.common.exception.GlobalExceptionHandler;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.admin.AdminDistributorController;
import com.buyology.ecommerce.distributor.billing.DistributorBillingController;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorExceptionHandler;
import com.buyology.ecommerce.distributor.company.controller.DistributorAccountController;
import com.buyology.ecommerce.distributor.company.controller.DistributorAuthController;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.company.service.DistributorAuthService;
import com.buyology.ecommerce.distributor.company.service.DistributorCompanyService;
import com.buyology.ecommerce.distributor.company.service.DistributorTeamService;
import com.buyology.ecommerce.distributor.order.controller.DistributorOrderController;
import com.buyology.ecommerce.distributor.order.service.DistributorApprovalService;
import com.buyology.ecommerce.distributor.order.service.DistributorCheckoutService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.controller.StripeWebhookController;
import com.buyology.ecommerce.distributor.payment.service.DistributorStripeService;
import com.buyology.ecommerce.infrastructure.config.SecurityConfig;
import com.buyology.ecommerce.role.RbacPolicy;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Who reaches what, through the real filter chain, the real JWT filter, method security and the real
 * DistributorAccess: the role matrix enforced on the server, company isolation, and distributor and staff
 * tokens kept apart. Services are mocks; what is checked is which caller, company and role reach them.
 */
class DistributorAccessMvcTest {

    static final UUID COMPANY_A = UUID.randomUUID();
    static final UUID COMPANY_B = UUID.randomUUID();
    static final UUID SUSPENDED_COMPANY = UUID.randomUUID();

    record Account(String token, UUID userId, UUID memberId, UUID companyId, DistributorMember.Role role,
                   DistributorMember.Status status, String audience, List<String> roles) {}

    static final Account OWNER_A = distributor("owner-a", COMPANY_A, DistributorMember.Role.OWNER, DistributorMember.Status.ACTIVE);
    static final Account BUYER_A = distributor("buyer-a", COMPANY_A, DistributorMember.Role.BUYER, DistributorMember.Status.ACTIVE);
    static final Account FINANCE_A = distributor("finance-a", COMPANY_A, DistributorMember.Role.FINANCE, DistributorMember.Status.ACTIVE);
    static final Account LOGISTICS_A = distributor("logistics-a", COMPANY_A, DistributorMember.Role.LOGISTICS, DistributorMember.Status.ACTIVE);
    static final Account OWNER_B = distributor("owner-b", COMPANY_B, DistributorMember.Role.OWNER, DistributorMember.Status.ACTIVE);
    static final Account OWNER_SUSPENDED = distributor("owner-suspended", SUSPENDED_COMPANY, DistributorMember.Role.OWNER,
            DistributorMember.Status.ACTIVE);
    static final Account BUYER_DISABLED = distributor("buyer-disabled", COMPANY_A, DistributorMember.Role.BUYER,
            DistributorMember.Status.DISABLED);
    /** A distributor member's token minted for the staff dashboard audience. */
    static final Account OWNER_A_WRONG_AUDIENCE = new Account("owner-a-dashboard", UUID.randomUUID(), UUID.randomUUID(), COMPANY_A,
            DistributorMember.Role.OWNER, DistributorMember.Status.ACTIVE, "dashboard", List.of("DISTRIBUTOR"));
    static final Account STAFF = new Account("staff", UUID.randomUUID(), null, null, null, null, "dashboard", List.of("ADMIN"));
    static final Account SUPERADMIN = new Account("superadmin", UUID.randomUUID(), null, null, null, null, "dashboard",
            List.of("SUPERADMIN"));

    static Account distributor(String token, UUID company, DistributorMember.Role role, DistributorMember.Status status) {
        return new Account(token, UUID.randomUUID(), UUID.randomUUID(), company, role, status, "distributor", List.of("DISTRIBUTOR"));
    }

    @Configuration(proxyBeanMethods = false)
    static class Wiring {
        final TokenService tokens = mock(TokenService.class);
        final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        final UserRepository users = mock(UserRepository.class);
        final UserRoleRepository roles = mock(UserRoleRepository.class);
        final RolePermissionRepository grants = mock(RolePermissionRepository.class);
        final DistributorMemberRepository members = mock(DistributorMemberRepository.class);
        final DistributorCompanyRepository companies = mock(DistributorCompanyRepository.class);

        final DistributorCheckoutService checkout = mock(DistributorCheckoutService.class);
        final DistributorOrderService orders = mock(DistributorOrderService.class);
        final DistributorApprovalService approvals = mock(DistributorApprovalService.class);
        final DistributorInvoiceService invoices = mock(DistributorInvoiceService.class);
        final DistributorCompanyService companyService = mock(DistributorCompanyService.class);
        final DistributorTeamService team = mock(DistributorTeamService.class);
        final DistributorStripeService stripe = mock(DistributorStripeService.class);
        final DistributorAuthService auth = mock(DistributorAuthService.class);

        Wiring() {
            for (Account account : List.of(OWNER_A, BUYER_A, FINANCE_A, LOGISTICS_A, OWNER_B, OWNER_SUSPENDED, BUYER_DISABLED,
                    OWNER_A_WRONG_AUDIENCE, STAFF, SUPERADMIN)) {
                register(account);
            }
            company(COMPANY_A, DistributorCompany.Status.ACTIVE);
            company(COMPANY_B, DistributorCompany.Status.ACTIVE);
            company(SUSPENDED_COMPANY, DistributorCompany.Status.SUSPENDED);
        }

        private void register(Account account) {
            UUID credentialId = UUID.nameUUIDFromBytes(account.token().getBytes());
            AuthCredentials credential = new AuthCredentials();
            credential.setId(credentialId);
            credential.setUserId(account.userId());
            credential.setIsActive(true);
            Users user = new Users();
            user.setId(account.userId());
            user.setUserType(Users.UserType.ADMIN);
            user.setStatus("ACTIVE");
            UUID roleId = UUID.nameUUIDFromBytes(String.join(",", account.roles()).getBytes());
            when(tokens.validateAccessToken(account.token())).thenReturn(true);
            when(tokens.getAuthCredentialId(account.token())).thenReturn(credentialId);
            when(tokens.getAudience(account.token())).thenReturn(account.audience());
            when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
            when(users.findById(account.userId())).thenReturn(Optional.of(user));
            when(roles.findRoleNamesByUserId(account.userId())).thenReturn(account.roles());
            when(roles.findRoleIdsByUserId(account.userId())).thenReturn(List.of(roleId));
            // Codes granted to the DISTRIBUTOR role by mistake in the console must never reach a member's token.
            when(grants.findPermissionCodesByRoleIds(List.of(roleId))).thenReturn(account.roles().contains("DISTRIBUTOR")
                    ? List.of("distributor:manage", "distributor:view", "order:read") : List.of());
            if (account.memberId() != null) {
                DistributorMember member = new DistributorMember();
                member.setId(account.memberId());
                member.setUserId(account.userId());
                member.setCompanyId(account.companyId());
                member.setRole(account.role());
                member.setName(account.token());
                member.setStatus(account.status());
                when(members.findByUserId(account.userId())).thenReturn(Optional.of(member));
            }
        }

        private void company(UUID id, DistributorCompany.Status status) {
            DistributorCompany company = new DistributorCompany();
            company.setId(id);
            company.setStatus(status);
            when(companies.findById(id)).thenReturn(Optional.of(company));
        }

        @Bean TokenService tokenService() { return tokens; }
        @Bean AuthCredentialRepository authCredentialRepository() { return credentials; }
        @Bean UserRepository userRepository() { return users; }
        @Bean UserRoleRepository userRoleRepository() { return roles; }
        @Bean RolePermissionRepository rolePermissionRepository() { return grants; }
        @Bean UserPermissionRepository userPermissionRepository() { return mock(UserPermissionRepository.class); }
        @Bean DistributorCompanyRepository distributorCompanyRepository() { return companies; }
        @Bean DistributorAccess distributorAccess() { return new DistributorAccess(members, companies); }
        @Bean DistributorCheckoutService distributorCheckoutService() { return checkout; }
        @Bean DistributorOrderService distributorOrderService() { return orders; }
        @Bean DistributorApprovalService distributorApprovalService() { return approvals; }
        @Bean DistributorInvoiceService distributorInvoiceService() { return invoices; }
        @Bean DistributorCompanyService distributorCompanyService() { return companyService; }
        @Bean DistributorTeamService distributorTeamService() { return team; }
        @Bean DistributorStripeService distributorStripeService() { return stripe; }
        @Bean DistributorAuthService distributorAuthService() { return auth; }
    }

    private interface Check {
        void against(MockMvc mvc, Wiring wiring) throws Exception;
    }

    private void with(Check check) {
        new WebApplicationContextRunner()
                .withUserConfiguration(Wiring.class, SecurityConfig.class)
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class, SecurityAutoConfiguration.class))
                .withBean("rbacPolicy", RbacPolicy.class, () -> new RbacPolicy(false))
                .withBean(GlobalExceptionHandler.class)
                .withBean(DistributorExceptionHandler.class)
                .withBean(DistributorOrderController.class)
                .withBean(DistributorBillingController.class)
                .withBean(DistributorAccountController.class)
                .withBean(DistributorAuthController.class)
                .withBean(AdminDistributorController.class)
                .withBean(StripeWebhookController.class)
                .withPropertyValues("app.cors.allowed-origins=https://distributor.dithari.com")
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                            .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
                    check.against(mvc, context.getBean(Wiring.class));
                });
    }

    private static MockHttpServletResponse call(MockMvc mvc, Account account, MockHttpServletRequestBuilder request) throws Exception {
        if (account != null) {
            request.header("Authorization", "Bearer " + account.token()).header("X-Client-Type", account.audience());
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String code(MockHttpServletResponse response) throws Exception {
        JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
        return body.path("data").path("code").asText(null);
    }

    private static DistributorPrincipal principalOf(ArgumentCaptor<DistributorPrincipal> captor) {
        return captor.getValue();
    }

    // ── the role matrix ──────────────────────────────────────────────────────────

    @Test
    void buyersCheckOutFinanceAndLogisticsDoNot() {
        with((mvc, w) -> {
            assertThat(call(mvc, BUYER_A, json(post("/api/distributor/orders"), "{}")).getStatus()).isEqualTo(201);
            ArgumentCaptor<DistributorPrincipal> caller = ArgumentCaptor.forClass(DistributorPrincipal.class);
            verify(w.checkout).placeOrder(caller.capture(), any());
            assertThat(principalOf(caller).companyId()).isEqualTo(COMPANY_A);
            assertThat(principalOf(caller).role()).isEqualTo(DistributorMember.Role.BUYER);

            MockHttpServletResponse finance = call(mvc, FINANCE_A, json(post("/api/distributor/orders"), "{}"));
            assertThat(finance.getStatus()).isEqualTo(403);
            assertThat(code(finance)).isEqualTo("forbidden");
            assertThat(call(mvc, LOGISTICS_A, json(post("/api/distributor/checkout/quote"), "{}")).getStatus()).isEqualTo(403);
            verify(w.checkout, never()).quote(any(), any());
        });
    }

    @Test
    void onlyOwnersAndFinanceApprove() {
        with((mvc, w) -> {
            assertThat(call(mvc, BUYER_A, post("/api/distributor/approvals/APR-1/approve")).getStatus()).isEqualTo(403);
            assertThat(call(mvc, LOGISTICS_A, json(post("/api/distributor/approvals/APR-1/reject"), "{\"reason\":\"no\"}"))
                    .getStatus()).isEqualTo(403);
            verify(w.approvals, never()).approve(any(), any());
            assertThat(call(mvc, FINANCE_A, post("/api/distributor/approvals/APR-1/approve")).getStatus()).isEqualTo(200);
            verify(w.approvals).approve(any(), eq("APR-1"));
        });
    }

    @Test
    void moneyPagesAreForOwnersAndFinance() {
        with((mvc, w) -> {
            assertThat(call(mvc, LOGISTICS_A, get("/api/distributor/invoices")).getStatus()).isEqualTo(403);
            assertThat(call(mvc, BUYER_A, get("/api/distributor/statement")).getStatus()).isEqualTo(403);
            assertThat(call(mvc, BUYER_A, get("/api/distributor/credit")).getStatus()).isEqualTo(403);
            assertThat(call(mvc, BUYER_A, get("/api/distributor/invoices")).getStatus()).as("buyers see invoices").isEqualTo(200);
            assertThat(call(mvc, FINANCE_A, get("/api/distributor/statement?from=2026-01-01&to=2026-11-29")).getStatus()).isEqualTo(200);
        });
    }

    @Test
    void theTeamIsManagedByOwners() {
        with((mvc, w) -> {
            String invite = "{\"name\":\"New Buyer\",\"email\":\"new@acme.example\",\"role\":\"buyer\"}";
            assertThat(call(mvc, BUYER_A, json(post("/api/distributor/team/invites"), invite)).getStatus()).isEqualTo(403);
            assertThat(call(mvc, FINANCE_A, json(post("/api/distributor/team/invites"), invite)).getStatus()).isEqualTo(403);
            verify(w.team, never()).invite(any(), any(), any(), any(), any());
            assertThat(call(mvc, OWNER_A, json(post("/api/distributor/team/invites"), invite)).getStatus()).isEqualTo(201);
            verify(w.team).invite(eq(COMPANY_A), eq("New Buyer"), eq("new@acme.example"), eq("buyer"), eq(OWNER_A.userId()));
        });
    }

    // ── company isolation ────────────────────────────────────────────────────────

    @Test
    void everyCallIsScopedToTheCallersOwnCompany() {
        with((mvc, w) -> {
            when(w.orders.get(eq(COMPANY_B), eq("DO-261129-0001"))).thenThrow(DistributorException.notFound());
            MockHttpServletResponse otherCompanysOrder = call(mvc, OWNER_B, get("/api/distributor/orders/DO-261129-0001"));
            assertThat(otherCompanysOrder.getStatus()).isEqualTo(404);
            assertThat(code(otherCompanysOrder)).isEqualTo("not_found");
            verify(w.orders, never()).get(eq(COMPANY_A), any());

            call(mvc, OWNER_A, get("/api/distributor/invoices"));
            verify(w.invoices).list(eq(COMPANY_A), any());
            verify(w.invoices, never()).list(eq(COMPANY_B), any());

            call(mvc, OWNER_B, get("/api/distributor/orders"));
            verify(w.orders).list(eq(COMPANY_B), any());
        });
    }

    @Test
    void aSuspendedCompanyOrDisabledMemberIsRefused() {
        with((mvc, w) -> {
            MockHttpServletResponse suspended = call(mvc, OWNER_SUSPENDED, get("/api/distributor/orders"));
            assertThat(suspended.getStatus()).isEqualTo(403);
            assertThat(code(suspended)).isEqualTo("company_suspended");
            MockHttpServletResponse disabled = call(mvc, BUYER_DISABLED, get("/api/distributor/orders"));
            assertThat(disabled.getStatus()).isEqualTo(403);
            assertThat(code(disabled)).isEqualTo("member_disabled");
            verify(w.orders, never()).list(any(), any());
        });
    }

    // ── distributor and staff kept apart ─────────────────────────────────────────

    @Test
    void staffTokensDoNotOpenTheDistributorApi() {
        with((mvc, w) -> {
            assertThat(call(mvc, STAFF, get("/api/distributor/session")).getStatus()).isEqualTo(403);
            assertThat(call(mvc, SUPERADMIN, get("/api/distributor/session")).getStatus()).isEqualTo(403);
            verify(w.companyService, never()).session(any());
        });
    }

    @Test
    void distributorTokensDoNotOpenTheAdminApi() {
        with((mvc, w) -> {
            // The member's role was (wrongly) granted distributor:view and distributor:manage; it still gets nothing.
            assertThat(call(mvc, OWNER_A, get("/api/admin/distributors")).getStatus()).isEqualTo(403);
            assertThat(call(mvc, OWNER_A, json(post("/api/admin/distributors"), "{}")).getStatus()).isEqualTo(403);
            // An ordinary admin without the distributor permissions is refused too: no legacy fallback here.
            assertThat(call(mvc, STAFF, get("/api/admin/distributors")).getStatus()).isEqualTo(403);
            verify(w.companyService, never()).list(any(), any(), any());
            assertThat(call(mvc, SUPERADMIN, get("/api/admin/distributors")).getStatus()).isEqualTo(200);
        });
    }

    @Test
    void aDistributorTokenForTheWrongAudienceIsNotASession() {
        with((mvc, w) -> {
            int status = call(mvc, OWNER_A_WRONG_AUDIENCE, get("/api/distributor/session")).getStatus();
            assertThat(status).isIn(401, 403);
            verify(w.companyService, never()).session(any());
        });
    }

    @Test
    void signInAndTheStripeWebhookArePublic() {
        with((mvc, w) -> {
            when(w.auth.signin(any(), any())).thenReturn(ResponseEntity.ok(new ApiResponse<>(200, "ok", null)));
            assertThat(call(mvc, null, json(post("/api/distributor/auth/signin"), "{\"email\":\"a@b.co\",\"password\":\"x\"}"))
                    .getStatus()).isEqualTo(200);
            when(w.stripe.handleWebhook(any(), any())).thenReturn(new DistributorStripeService.WebhookOutcome(HttpStatus.OK, "ignored"));
            assertThat(call(mvc, null, json(post("/api/payments/stripe/webhook"), "{}").header("Stripe-Signature", "t=1,v1=x"))
                    .getStatus()).isEqualTo(200);
            // Everything else under /api/distributor needs a session.
            assertThat(call(mvc, null, get("/api/distributor/orders")).getStatus()).isIn(401, 403);
        });
    }
}
