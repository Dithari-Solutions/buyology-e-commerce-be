package com.buyology.ecommerce.distributor.company;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AddressInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.ProfileInput;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.company.service.DistributorCompanyService;
import com.buyology.ecommerce.distributor.company.service.DistributorTeamService;
import com.buyology.ecommerce.distributor.config.DistributorPolicyProperties;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The owner's profile edit: contact, billing address and delivery notes only; staff are told what changed. */
class DistributorProfileTest {

    private final DistributorCompanyRepository companies = mock(DistributorCompanyRepository.class);
    private final DistributorMemberRepository members = mock(DistributorMemberRepository.class);
    private final DistributorCommerceMailer mailer = mock(DistributorCommerceMailer.class);
    private final DistributorPolicyProperties policy = new DistributorPolicyProperties();
    private final DistributorCompanyService service = new DistributorCompanyService(companies, members,
            mock(CountryRepository.class), mock(StoreRepository.class), mock(DistributorInvoiceRepository.class),
            mock(DistributorTeamService.class), mock(DistributorAudit.class), new DistributorProperties(), policy, mailer);

    private final DistributorCompany company = new DistributorCompany();
    private final DistributorPrincipal owner = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            DistributorMember.Role.OWNER, "Aisha", null);

    @BeforeEach
    void setUp() {
        company.setId(owner.companyId());
        company.setName("Gulf Devices LLC");
        company.setTaxId("TRN-1");
        company.setCreditLimit(new BigDecimal("50000.00"));
        company.setContactName("Aisha");
        company.setContactEmail("aisha@gulf.test");
        when(companies.findById(owner.companyId())).thenReturn(Optional.of(company));
        when(members.findByCompanyIdOrderByCreatedAtAsc(owner.companyId())).thenReturn(List.of());
    }

    @Test
    void theOwnerChangesContactAddressAndNotes() {
        var account = service.updateProfile(owner, new ProfileInput("Aisha Rahman", "ops@gulf.test", "+971 50 123 4567",
                new AddressInput("Unit 4", "", "Dubai", "Dubai", "", "UAE"), "Dock 3, 9am to 5pm"));

        assertThat(company.getContactEmail()).isEqualTo("ops@gulf.test");
        assertThat(company.getAddressLine1()).isEqualTo("Unit 4");
        assertThat(company.getAddressLine2()).as("blank clears").isNull();
        assertThat(account.deliveryNotes()).isEqualTo("Dock 3, 9am to 5pm");
        assertThat(company.getName()).isEqualTo("Gulf Devices LLC");
        assertThat(company.getTaxId()).isEqualTo("TRN-1");
        assertThat(company.getCreditLimit()).isEqualByComparingTo("50000.00");
        verify(mailer).staffProfileChanged(eq("Gulf Devices LLC"), any());
    }

    @Test
    void badContactDetailsAreRefusedAndNothingChanges() {
        assertThatThrownBy(() -> service.updateProfile(owner, new ProfileInput(null, "not-an-email", null, null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "contactEmail"));
        assertThatThrownBy(() -> service.updateProfile(owner, new ProfileInput(null, null, "call me", null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "contactPhone"));
        assertThatThrownBy(() -> service.updateProfile(owner, new ProfileInput(" ", null, null, null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "contactName"));
        verify(companies, never()).save(any());
        verify(mailer, never()).staffProfileChanged(any(), any());
    }

    @Test
    void theLegalFieldsAreNotEvenInTheBody() {
        // The legal name, tax ID and credit terms are not fields of ProfileInput: a body naming them is refused by
        // the JSON reader (unknown properties fail) before any of this runs.
        ObjectMapper strict = new ObjectMapper();
        assertThatThrownBy(() -> strict.readValue("{\"taxId\":\"X\"}", ProfileInput.class))
                .isInstanceOf(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class);
    }
}
