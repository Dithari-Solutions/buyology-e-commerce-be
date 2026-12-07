package com.buyology.ecommerce.user.service;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.membership.repository.B2bMembershipApplicationRepository;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.dto.ProfileResponse;
import com.buyology.ecommerce.user.repository.UserAddressRepository;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.buyology.ecommerce.verification.service.PhoneVerificationGuard;
import com.buyology.ecommerce.verification.service.TwilioVerifyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * While verification SMS is switched off, a saved phone number counts as verified: the profile says
 * so (no "Verify" button in any client) and the giveaway does not ask for a code. A number is still
 * required. With SMS on, the stored flag decides again.
 */
class PhoneVerificationOffTest {

    private final UserRepository userRepo = mock(UserRepository.class);
    private final UserProfilesRepository profilesRepo = mock(UserProfilesRepository.class);
    private final PhoneVerificationGuard guard = mock(PhoneVerificationGuard.class);

    private final UserProfileService service = new UserProfileService(
            userRepo, profilesRepo, mock(UserAddressRepository.class), mock(AuthCredentialRepository.class),
            mock(CountryRepository.class), mock(ContaboObjectService.class), mock(TwilioVerifyService.class),
            guard, mock(B2bMembershipApplicationRepository.class));

    private final UUID userId = UUID.randomUUID();
    private final UserProfiles profile = new UserProfiles();

    @BeforeEach
    void setUp() {
        Users user = new Users();
        user.setId(userId);
        user.setFirstName("Aysel");
        profile.setUser(user);
        when(userRepo.findById(userId)).thenReturn(Optional.of(user));
        when(profilesRepo.findByUser(user)).thenReturn(Optional.of(profile));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void smsOff_savedUnverifiedNumberCountsAsVerified() {
        when(guard.isPhoneOtpEnabled()).thenReturn(false);
        profile.setPhoneNumber("+971501234567");
        profile.setPhoneVerified(false);

        ProfileResponse res = service.getProfile(userId);

        assertTrue(res.isPhoneVerified());
        assertFalse(res.isPhoneVerificationAvailable());
        assertEquals(List.of(), service.missingForContactableAction(userId));
        assertFalse(profile.isPhoneVerified(), "the stored flag is left alone");
    }

    @Test
    void smsOff_numberIsStillRequired() {
        when(guard.isPhoneOtpEnabled()).thenReturn(false);
        profile.setPhoneNumber(null);
        profile.setPhoneVerified(false);

        assertEquals(List.of("phoneNumber"), service.missingForContactableAction(userId));
        assertTrue(service.getProfile(userId).getMissingFields().contains("phoneNumber"));
    }

    @Test
    void smsOn_unverifiedNumberStillNeedsTheCode() {
        when(guard.isPhoneOtpEnabled()).thenReturn(true);
        profile.setPhoneNumber("+971501234567");
        profile.setPhoneVerified(false);

        assertFalse(service.getProfile(userId).isPhoneVerified());
        assertEquals(List.of("phoneVerification"), service.missingForContactableAction(userId));
    }

    @Test
    void verifiedNumberIsVerifiedEitherWay() {
        profile.setPhoneNumber("+971501234567");
        profile.setPhoneVerified(true);
        for (boolean smsOn : new boolean[] {true, false}) {
            when(guard.isPhoneOtpEnabled()).thenReturn(smsOn);
            assertTrue(service.getProfile(userId).isPhoneVerified());
            assertEquals(List.of(), service.missingForContactableAction(userId));
        }
    }
}
