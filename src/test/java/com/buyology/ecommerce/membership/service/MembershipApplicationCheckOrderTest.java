package com.buyology.ecommerce.membership.service;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.exception.FileValidationException;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.membership.dto.MembershipApplicationRequest;
import com.buyology.ecommerce.membership.repository.B2bCountryRepository;
import com.buyology.ecommerce.membership.repository.B2bMembershipApplicationRepository;
import com.buyology.ecommerce.membership.repository.B2bMembershipRepository;
import com.buyology.ecommerce.membership.repository.B2bSetupTokenRepository;
import com.buyology.ecommerce.membership.repository.CreditUsageRepository;
import com.buyology.ecommerce.membership.repository.WalletRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.buyology.ecommerce.verification.domain.ContactVerification.Channel;
import com.buyology.ecommerce.verification.service.ContactVerificationService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * POST /api/membership/apply needs no login, and reading an upload is the most expensive thing it
 * does. So the file is not touched until the caller has proved their email and phone: an anonymous
 * caller used to reach the image decoder with nothing more than a multipart request.
 */
class MembershipApplicationCheckOrderTest {

    private final ContactVerificationService verification = mock(ContactVerificationService.class);
    private final B2bMembershipService service = new B2bMembershipService(
            mock(B2bMembershipApplicationRepository.class), mock(B2bMembershipRepository.class),
            mock(WalletRepository.class), mock(WalletService.class), mock(EmailService.class),
            mock(B2bCountryRepository.class), mock(B2bSetupTokenRepository.class), mock(UserRepository.class),
            mock(AuthCredentialRepository.class), mock(CreditUsageRepository.class), verification,
            mock(ContaboObjectService.class));

    private static MembershipApplicationRequest application() {
        MembershipApplicationRequest request = new MembershipApplicationRequest();
        request.setContactEmail("applicant@example.test");
        request.setContactMobile("+971501234567");
        request.setPassword("Correct-Horse-9-Battery");
        request.setConfirmedPassword("Correct-Horse-9-Battery");
        return request;
    }

    @Test
    void anUnverifiedCallerNeverGetsTheirUploadRead() throws IOException {
        MultipartFile license = mock(MultipartFile.class);
        when(license.isEmpty()).thenReturn(false);
        doThrow(new IllegalStateException("Please verify your email address before submitting."))
                .when(verification).requireVerified(eq(Channel.EMAIL), any(), any());

        assertThatThrownBy(() -> service.submitApplication(application(), license))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Please verify");

        verify(license, never()).getInputStream();
        verify(license, never()).getOriginalFilename();
    }

    @Test
    void aVerifiedApplicantStillHasTheirDocumentChecked() {
        MockMultipartFile fake = new MockMultipartFile(
                "tradeLicense", "license.pdf", "application/pdf", "not a pdf".getBytes());

        assertThatThrownBy(() -> service.submitApplication(application(), fake))
                .isInstanceOf(FileValidationException.class);
    }

    @Test
    void aMissingDocumentIsStillAnsweredFirst() {
        assertThatThrownBy(() -> service.submitApplication(application(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("required");
    }
}
