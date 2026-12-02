package com.buyology.ecommerce.distributor.web;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.common.exception.GlobalExceptionHandler;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.agreement.AdminAgreementController;
import com.buyology.ecommerce.distributor.agreement.AgreementService;
import com.buyology.ecommerce.distributor.agreement.DistributorAgreementController;
import com.buyology.ecommerce.distributor.common.DistributorExceptionHandler;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.compliance.AdminComplianceController;
import com.buyology.ecommerce.distributor.compliance.ComplianceService;
import com.buyology.ecommerce.distributor.compliance.DistributorComplianceController;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.lead.AdminLeadController;
import com.buyology.ecommerce.distributor.lead.DistributorLeadController;
import com.buyology.ecommerce.distributor.lead.LeadService;
import com.buyology.ecommerce.distributor.mdf.AdminMdfController;
import com.buyology.ecommerce.distributor.mdf.DistributorMdfController;
import com.buyology.ecommerce.distributor.mdf.MdfService;
import com.buyology.ecommerce.distributor.programme.AdminProgrammeController;
import com.buyology.ecommerce.distributor.programme.DistributorProgrammeController;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammeSummaryService;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.reseller.AdminResellerController;
import com.buyology.ecommerce.distributor.reseller.DistributorResellerController;
import com.buyology.ecommerce.distributor.reseller.ResellerService;
import com.buyology.ecommerce.distributor.sellout.AdminSellOutController;
import com.buyology.ecommerce.distributor.sellout.DistributorSellOutController;
import com.buyology.ecommerce.distributor.sellout.SellOutService;
import com.buyology.ecommerce.distributor.support.AdminSupportController;
import com.buyology.ecommerce.distributor.support.DistributorSupportController;
import com.buyology.ecommerce.distributor.support.SupportService;
import com.buyology.ecommerce.distributor.target.AdminTargetController;
import com.buyology.ecommerce.distributor.target.DistributorTargetController;
import com.buyology.ecommerce.distributor.target.TargetService;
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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The programme and network endpoints through the real filter chain, JWT filter, method security and
 * DistributorAccess: the dashboard's role matrix on the server, company scope, and the admin permissions
 * (programme, support, and payments for paying money out). Services are mocks; what is checked is who reaches them.
 */
class ProgrammeAccessMvcTest {

    static final UUID COMPANY_A = UUID.randomUUID();
    static final UUID COMPANY_B = UUID.randomUUID();

    record Account(String token, UUID userId, UUID memberId, UUID companyId, DistributorMember.Role role, String audience,
                   List<String> roles, List<String> grants) {}

    static Account member(String token, UUID company, DistributorMember.Role role) {
        return new Account(token, UUID.randomUUID(), UUID.randomUUID(), company, role, "distributor", List.of("DISTRIBUTOR"), List.of());
    }

    static Account staff(String token, String role, String... grants) {
        return new Account(token, UUID.randomUUID(), null, null, null, "dashboard", List.of(role), List.of(grants));
    }

    static final Account OWNER_A = member("owner-a", COMPANY_A, DistributorMember.Role.OWNER);
    static final Account BUYER_A = member("buyer-a", COMPANY_A, DistributorMember.Role.BUYER);
    static final Account FINANCE_A = member("finance-a", COMPANY_A, DistributorMember.Role.FINANCE);
    static final Account LOGISTICS_A = member("logistics-a", COMPANY_A, DistributorMember.Role.LOGISTICS);
    static final Account OWNER_B = member("owner-b", COMPANY_B, DistributorMember.Role.OWNER);
    static final Account PLAIN_STAFF = staff("staff", "ADMIN");
    static final Account PROGRAMME = staff("programme", "CHANNEL_MANAGER", "distributor:programme");
    static final Account PAYMENTS = staff("payments", "FINANCE_STAFF", "distributor:payments");
    static final Account SUPPORT = staff("support", "SUPPORT_AGENT", "distributor:support");
    static final Account VIEWER = staff("viewer", "AUDITOR", "distributor:view");
    static final Account SUPERADMIN = staff("superadmin", "SUPERADMIN");

    @Configuration(proxyBeanMethods = false)
    static class Wiring {
        final TokenService tokens = mock(TokenService.class);
        final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        final UserRepository users = mock(UserRepository.class);
        final UserRoleRepository roles = mock(UserRoleRepository.class);
        final RolePermissionRepository grants = mock(RolePermissionRepository.class);
        final DistributorMemberRepository members = mock(DistributorMemberRepository.class);
        final DistributorCompanyRepository companies = mock(DistributorCompanyRepository.class);

        final ResellerService resellers = mock(ResellerService.class);
        final LeadService leads = mock(LeadService.class);
        final SellOutService sellOut = mock(SellOutService.class);
        final TargetService targets = mock(TargetService.class);
        final MdfService mdf = mock(MdfService.class);
        final AgreementService agreements = mock(AgreementService.class);
        final ComplianceService compliance = mock(ComplianceService.class);
        final SupportService support = mock(SupportService.class);
        final ProgrammeSummaryService summaries = mock(ProgrammeSummaryService.class);
        final ProgrammeFileService files = mock(ProgrammeFileService.class);
        final ProgrammeCompanies programmeCompanies = mock(ProgrammeCompanies.class);

        Wiring() {
            for (Account account : List.of(OWNER_A, BUYER_A, FINANCE_A, LOGISTICS_A, OWNER_B, PLAIN_STAFF, PROGRAMME, PAYMENTS,
                    SUPPORT, VIEWER, SUPERADMIN)) {
                register(account);
            }
            for (UUID id : List.of(COMPANY_A, COMPANY_B)) {
                DistributorCompany company = new DistributorCompany();
                company.setId(id);
                company.setStatus(DistributorCompany.Status.ACTIVE);
                when(companies.findById(id)).thenReturn(Optional.of(company));
            }
            ProgrammeFile file = new ProgrammeFile();
            file.setId(UUID.randomUUID());
            file.setFileName("proof.pdf");
            file.setContentType("application/pdf");
            file.setSizeBytes(10);
            when(files.upload(any(), any(), any(), any(), any())).thenReturn(file);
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
            UUID roleId = UUID.nameUUIDFromBytes(("role-" + account.token()).getBytes());
            when(tokens.validateAccessToken(account.token())).thenReturn(true);
            when(tokens.getAuthCredentialId(account.token())).thenReturn(credentialId);
            when(tokens.getAudience(account.token())).thenReturn(account.audience());
            when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
            when(users.findById(account.userId())).thenReturn(Optional.of(user));
            when(roles.findRoleNamesByUserId(account.userId())).thenReturn(account.roles());
            when(roles.findRoleIdsByUserId(account.userId())).thenReturn(List.of(roleId));
            // A distributor role wrongly granted programme codes in the console must still open nothing for staff.
            when(grants.findPermissionCodesByRoleIds(List.of(roleId))).thenReturn(account.roles().contains("DISTRIBUTOR")
                    ? List.of("distributor:programme", "distributor:payments", "distributor:support") : account.grants());
            if (account.memberId() != null) {
                DistributorMember member = new DistributorMember();
                member.setId(account.memberId());
                member.setUserId(account.userId());
                member.setCompanyId(account.companyId());
                member.setRole(account.role());
                member.setName(account.token());
                member.setStatus(DistributorMember.Status.ACTIVE);
                when(members.findByUserId(account.userId())).thenReturn(Optional.of(member));
            }
        }

        @Bean TokenService tokenService() { return tokens; }
        @Bean AuthCredentialRepository authCredentialRepository() { return credentials; }
        @Bean UserRepository userRepository() { return users; }
        @Bean UserRoleRepository userRoleRepository() { return roles; }
        @Bean RolePermissionRepository rolePermissionRepository() { return grants; }
        @Bean UserPermissionRepository userPermissionRepository() { return mock(UserPermissionRepository.class); }
        @Bean DistributorCompanyRepository distributorCompanyRepository() { return companies; }
        @Bean DistributorAccess distributorAccess() { return new DistributorAccess(members, companies); }
        @Bean ResellerService resellerService() { return resellers; }
        @Bean LeadService leadService() { return leads; }
        @Bean SellOutService sellOutService() { return sellOut; }
        @Bean TargetService targetService() { return targets; }
        @Bean MdfService mdfService() { return mdf; }
        @Bean AgreementService agreementService() { return agreements; }
        @Bean ComplianceService complianceService() { return compliance; }
        @Bean SupportService supportService() { return support; }
        @Bean ProgrammeSummaryService programmeSummaryService() { return summaries; }
        @Bean ProgrammeFileService programmeFileService() { return files; }
        @Bean ProgrammeCompanies programmeCompanies() { return programmeCompanies; }
        @Bean StaffCaller staffCaller() { return mock(StaffCaller.class); }
        @Bean ProgrammeProperties programmeProperties() { return new ProgrammeProperties(); }
        @Bean DistributorProperties distributorProperties() { return new DistributorProperties(); }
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
                .withBean(DistributorResellerController.class).withBean(DistributorLeadController.class)
                .withBean(DistributorSellOutController.class).withBean(DistributorTargetController.class)
                .withBean(DistributorMdfController.class).withBean(DistributorAgreementController.class)
                .withBean(DistributorComplianceController.class).withBean(DistributorSupportController.class)
                .withBean(DistributorProgrammeController.class)
                .withBean(AdminResellerController.class).withBean(AdminLeadController.class).withBean(AdminSellOutController.class)
                .withBean(AdminTargetController.class).withBean(AdminMdfController.class).withBean(AdminAgreementController.class)
                .withBean(AdminComplianceController.class).withBean(AdminSupportController.class)
                .withBean(AdminProgrammeController.class)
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

    private static int status(MockMvc mvc, Account account, MockHttpServletRequestBuilder request) throws Exception {
        return call(mvc, account, request).getStatus();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String code(MockHttpServletResponse response) throws Exception {
        JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
        return body.path("data").path("code").asText(null);
    }

    // ── the distributor role matrix ──────────────────────────────────────────────

    @Test
    void resellersAreSeenByOwnersAndBuyersAndManagedByOwners() {
        with((mvc, w) -> {
            assertThat(status(mvc, BUYER_A, get("/api/distributor/resellers"))).isEqualTo(200);
            assertThat(status(mvc, LOGISTICS_A, get("/api/distributor/resellers"))).isEqualTo(403);
            assertThat(status(mvc, FINANCE_A, get("/api/distributor/resellers/export"))).isEqualTo(403);
            String invite = "{\"company\":\"Capital\",\"contactName\":\"Ali\",\"email\":\"ali@c.example\",\"phone\":\"+971501234567\","
                    + "\"city\":\"Dubai\",\"country\":\"AE\",\"priceLevel\":\"level_1\",\"accountManagerId\":\"x\"}";
            MockHttpServletResponse buyer = call(mvc, BUYER_A, json(post("/api/distributor/resellers"), invite));
            assertThat(buyer.getStatus()).isEqualTo(403);
            assertThat(code(buyer)).isEqualTo("forbidden");
            verify(w.resellers, never()).invite(any(), any());
            assertThat(status(mvc, OWNER_A, json(post("/api/distributor/resellers"), invite))).isEqualTo(201);
            assertThat(status(mvc, BUYER_A, json(post("/api/distributor/resellers/" + UUID.randomUUID() + "/notes"), "{\"text\":\"hi\"}")))
                    .as("buyers may add notes").isEqualTo(200);
        });
    }

    @Test
    void eachProgrammeAreaFollowsTheDashboardMatrix() {
        with((mvc, w) -> {
            assertThat(status(mvc, FINANCE_A, get("/api/distributor/leads"))).isEqualTo(403);
            assertThat(status(mvc, BUYER_A, get("/api/distributor/leads"))).isEqualTo(200);
            assertThat(status(mvc, FINANCE_A, get("/api/distributor/sell-out/reports"))).isEqualTo(403);
            assertThat(status(mvc, LOGISTICS_A, get("/api/distributor/sell-out/reports"))).isEqualTo(200);
            assertThat(status(mvc, LOGISTICS_A, get("/api/distributor/targets"))).isEqualTo(403);
            assertThat(status(mvc, FINANCE_A, get("/api/distributor/targets"))).isEqualTo(200);
            assertThat(status(mvc, FINANCE_A, get("/api/distributor/mdf"))).isEqualTo(403);
            assertThat(status(mvc, BUYER_A, get("/api/distributor/mdf"))).isEqualTo(200);
            assertThat(status(mvc, BUYER_A, get("/api/distributor/agreement"))).isEqualTo(403);
            assertThat(status(mvc, FINANCE_A, get("/api/distributor/agreement"))).isEqualTo(200);
            assertThat(status(mvc, BUYER_A, get("/api/distributor/compliance-documents"))).isEqualTo(403);
            assertThat(status(mvc, OWNER_A, get("/api/distributor/compliance-documents"))).isEqualTo(200);
            assertThat(status(mvc, LOGISTICS_A, get("/api/distributor/support/tickets"))).isEqualTo(200);
            assertThat(status(mvc, LOGISTICS_A, get("/api/distributor/programme/summary"))).isEqualTo(200);
        });
    }

    @Test
    void whoMayUploadDependsOnWhatTheFileIsFor() {
        with((mvc, w) -> {
            MockMultipartFile pdf = new MockMultipartFile("file", "proof.pdf", "application/pdf", "%PDF-1.7".getBytes());
            assertThat(status(mvc, LOGISTICS_A, multipart("/api/distributor/programme/files").file(pdf).param("purpose", "mdf_proof")))
                    .isEqualTo(403);
            assertThat(status(mvc, BUYER_A, multipart("/api/distributor/programme/files").file(pdf).param("purpose", "compliance_document")))
                    .isEqualTo(403);
            assertThat(status(mvc, BUYER_A, multipart("/api/distributor/programme/files").file(pdf).param("purpose", "mdf_proof")))
                    .isEqualTo(201);
            MockHttpServletResponse csv = call(mvc, OWNER_A, multipart("/api/distributor/programme/files").file(pdf)
                    .param("purpose", "sell_out_csv"));
            assertThat(csv.getStatus()).isEqualTo(400);
            assertThat(code(csv)).isEqualTo("invalid_input");
        });
    }

    @Test
    void everyCallIsScopedToTheCallersOwnCompany() {
        with((mvc, w) -> {
            call(mvc, OWNER_B, get("/api/distributor/resellers"));
            verify(w.resellers).list(COMPANY_B);
            verify(w.resellers, never()).list(COMPANY_A);
            call(mvc, OWNER_A, get("/api/distributor/leads/LD-10001"));
            verify(w.leads).get(COMPANY_A, "LD-10001");
            call(mvc, OWNER_B, post("/api/distributor/leads/LD-10001/accept"));
            ArgumentCaptor<DistributorPrincipal> caller = ArgumentCaptor.forClass(DistributorPrincipal.class);
            verify(w.leads).accept(caller.capture(), eq("LD-10001"));
            assertThat(caller.getValue().companyId()).isEqualTo(COMPANY_B);
            call(mvc, OWNER_A, get("/api/distributor/sell-out/reports/2026-10"));
            verify(w.sellOut).get(COMPANY_A, "2026-10");
        });
    }

    // ── the admin permissions ────────────────────────────────────────────────────

    @Test
    void programmeStaffRunTheProgrammeButCannotPayOrAnswerTickets() {
        with((mvc, w) -> {
            UUID company = UUID.randomUUID();
            assertThat(status(mvc, PROGRAMME, get("/api/admin/distributor-leads"))).isEqualTo(200);
            assertThat(status(mvc, PROGRAMME, json(post("/api/admin/distributor-leads"), "{}"))).isEqualTo(201);
            assertThat(status(mvc, PROGRAMME, post("/api/admin/distributor-sell-out/reports/" + company + "/2026-10/accept"))).isEqualTo(200);
            assertThat(status(mvc, PROGRAMME, post("/api/admin/distributor-targets/" + company + "/2026-Q3/settle"))).isEqualTo(403);
            verify(w.targets, never()).settle(any(), anyString());
            assertThat(status(mvc, PROGRAMME, json(post("/api/admin/distributor-support/tickets/SUP-1/reply"), "{\"body\":\"hi\"}")))
                    .isEqualTo(403);
            verify(w.support, never()).staffReply(anyString(), any());
            // The claim endpoint lets programme staff in; approving is refused in the service without distributor:payments.
            assertThat(status(mvc, PROGRAMME, json(post("/api/admin/distributor-mdf/requests/MDF-1/claim/decision"),
                    "{\"decision\":\"rejected\",\"reason\":\"no proof\"}"))).isEqualTo(200);
        });
    }

    @Test
    void settlingARebateTakesThePaymentsPermission() {
        with((mvc, w) -> {
            UUID company = UUID.randomUUID();
            assertThat(status(mvc, PAYMENTS, post("/api/admin/distributor-targets/" + company + "/2026-Q3/settle"))).isEqualTo(201);
            verify(w.targets).settle(company, "2026-Q3");
            assertThat(status(mvc, PAYMENTS, get("/api/admin/distributor-leads"))).isEqualTo(403);
            assertThat(status(mvc, PAYMENTS, json(put(company), "{}"))).isEqualTo(403);
        });
    }

    private static MockHttpServletRequestBuilder put(UUID company) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/admin/distributor-targets/" + company + "/2026-Q4");
    }

    @Test
    void supportAgentsWorkTheInboxOnly() {
        with((mvc, w) -> {
            assertThat(status(mvc, SUPPORT, get("/api/admin/distributor-support/tickets"))).isEqualTo(200);
            assertThat(status(mvc, SUPPORT, json(post("/api/admin/distributor-support/tickets/SUP-1/reply"), "{\"body\":\"hi\"}")))
                    .isEqualTo(200);
            assertThat(status(mvc, SUPPORT, get("/api/admin/distributor-documents"))).isEqualTo(403);
            assertThat(status(mvc, VIEWER, get("/api/admin/distributor-support/tickets"))).as("view reads the inbox").isEqualTo(200);
            assertThat(status(mvc, VIEWER, json(post("/api/admin/distributor-support/tickets/SUP-1/reply"), "{\"body\":\"hi\"}")))
                    .isEqualTo(403);
        });
    }

    @Test
    void staffWithoutTheProgrammePermissionsAreRefusedAndSuperadminIsNot() {
        with((mvc, w) -> {
            assertThat(status(mvc, PLAIN_STAFF, get("/api/admin/distributor-leads"))).isEqualTo(403);
            assertThat(status(mvc, PLAIN_STAFF, get("/api/admin/distributor-mdf/requests"))).isEqualTo(403);
            assertThat(status(mvc, VIEWER, get("/api/admin/distributor-agreements"))).isEqualTo(200);
            assertThat(status(mvc, VIEWER, json(put(UUID.randomUUID()), "{}"))).isEqualTo(403);
            assertThat(status(mvc, SUPERADMIN, post("/api/admin/distributor-targets/" + UUID.randomUUID() + "/2026-Q3/settle"))).isEqualTo(201);
        });
    }

    // ── distributor and staff sessions kept apart ────────────────────────────────

    @Test
    void distributorTokensNeverOpenAdminEndpointsAndStaffTokensNeverDistributorOnes() {
        with((mvc, w) -> {
            // The member's role was (wrongly) granted programme, payments and support codes; it still gets nothing.
            assertThat(status(mvc, OWNER_A, get("/api/admin/distributor-leads"))).isEqualTo(403);
            assertThat(status(mvc, OWNER_A, post("/api/admin/distributor-targets/" + COMPANY_A + "/2026-Q3/settle"))).isEqualTo(403);
            assertThat(status(mvc, OWNER_A, get("/api/admin/distributor-support/tickets"))).isEqualTo(403);
            verify(w.targets, never()).settle(any(), anyString());
            assertThat(status(mvc, SUPERADMIN, get("/api/distributor/resellers"))).isEqualTo(403);
            assertThat(status(mvc, PROGRAMME, get("/api/distributor/programme/summary"))).isEqualTo(403);
            assertThat(status(mvc, null, get("/api/distributor/leads"))).isIn(401, 403);
            assertThat(status(mvc, null, get("/api/admin/distributor-leads"))).isIn(401, 403);
        });
    }
}
