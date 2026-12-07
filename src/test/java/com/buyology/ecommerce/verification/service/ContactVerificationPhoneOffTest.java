package com.buyology.ecommerce.verification.service;

import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.infrastructure.config.OtpProperties;
import com.buyology.ecommerce.verification.domain.ContactVerification;
import com.buyology.ecommerce.verification.domain.ContactVerification.Channel;
import com.buyology.ecommerce.verification.repository.ContactVerificationRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The B2B and supplier sign-ups ask for a verified phone through this service. While verification
 * SMS is switched off no code can be sent, so a given number counts as verified; email is unchanged.
 */
class ContactVerificationPhoneOffTest {

    private static final String PHONE = "+971501234567";

    private final ContactVerificationRepository repo = mock(ContactVerificationRepository.class);
    private final PhoneVerificationGuard guard = mock(PhoneVerificationGuard.class);
    private final ContactVerificationService service;

    ContactVerificationPhoneOffTest() {
        OtpProperties otp = new OtpProperties();
        otp.setVerificationValidityMinutes(30);
        service = new ContactVerificationService(repo, mock(TwilioVerifyService.class),
                mock(EmailService.class), otp, guard);
    }

    @Test
    void smsOff_phoneCountsAsVerifiedWithoutACode() {
        when(guard.isPhoneOtpEnabled()).thenReturn(false);

        assertTrue(service.isVerified(Channel.PHONE, PHONE));
        assertDoesNotThrow(() -> service.requireVerified(Channel.PHONE, PHONE, "phone number"));
        verify(repo, never()).findTopByChannelAndTargetOrderByCreatedAtDesc(eq(Channel.PHONE), any());
    }

    @Test
    void smsOff_aMissingPhoneIsStillRefused() {
        when(guard.isPhoneOtpEnabled()).thenReturn(false);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.requireVerified(Channel.PHONE, null, "phone number"));
        assertEquals("Phone number is required", e.getMessage());
        assertFalse(service.isVerified(Channel.PHONE, "   "));
    }

    @Test
    void smsOff_emailStillNeedsItsCode() {
        when(guard.isPhoneOtpEnabled()).thenReturn(false);
        when(repo.findTopByChannelAndTargetOrderByCreatedAtDesc(Channel.EMAIL, "a@b.com"))
                .thenReturn(Optional.empty());

        assertFalse(service.isVerified(Channel.EMAIL, "a@b.com"));
        assertThrows(IllegalStateException.class,
                () -> service.requireVerified(Channel.EMAIL, "a@b.com", "email address"));
    }

    @Test
    void smsOn_phoneNeedsARecentVerification() {
        when(guard.isPhoneOtpEnabled()).thenReturn(true);
        when(repo.findTopByChannelAndTargetOrderByCreatedAtDesc(Channel.PHONE, PHONE))
                .thenReturn(Optional.empty());
        assertFalse(service.isVerified(Channel.PHONE, PHONE));
        assertThrows(IllegalStateException.class,
                () -> service.requireVerified(Channel.PHONE, PHONE, "phone number"));

        ContactVerification proof = new ContactVerification();
        proof.setChannel(Channel.PHONE);
        proof.setTarget(PHONE);
        proof.setVerified(true);
        proof.setVerifiedAt(Instant.now());
        when(repo.findTopByChannelAndTargetOrderByCreatedAtDesc(Channel.PHONE, PHONE))
                .thenReturn(Optional.of(proof));
        assertTrue(service.isVerified(Channel.PHONE, PHONE));
    }
}
