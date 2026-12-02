package com.buyology.ecommerce.infrastructure.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static com.buyology.ecommerce.infrastructure.filter.RateLimitingFilter.RateLimitTier.AUTH_GENERAL;
import static com.buyology.ecommerce.infrastructure.filter.RateLimitingFilter.RateLimitTier.PARTNERSHIP_FORM;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The public partner form has its own budget. In AUTH_GENERAL a script spamming it drained the bucket the
 * two-factor steps use, and kept staff from finishing their sign-in (BIZ-01).
 */
class RateLimitingFilterPartnershipTierTest {
    final RateLimitingFilter filter = new RateLimitingFilter(null, new ObjectMapper(), false, "", 0, 0, 0);

    @Test void thePartnerFormNoLongerSharesTheSignInBudget() {
        assertEquals(PARTNERSHIP_FORM, filter.determineTier("/api/partnership/requests"));
        assertEquals(AUTH_GENERAL, filter.determineTier("/auth/mfa/verify"));
        assertEquals(AUTH_GENERAL, filter.determineTier("/auth/mfa/enroll/confirm"));
    }

    @Test void itStaysLimitedWhenRedisIsDown() {
        // Each accepted request saves a row and can send an email.
        assertTrue(PARTNERSHIP_FORM.needsLocalFallback());
    }
}
