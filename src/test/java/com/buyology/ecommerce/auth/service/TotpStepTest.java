package com.buyology.ecommerce.auth.service;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Which time step a code belongs to. Tolerates one step of clock drift either way, as it always has. */
class TotpStepTest {

    private static final long PERIOD_SECONDS = 30;

    private final TotpService totp = new TotpService("Dithari Admin");
    private final String secret = totp.generateSecret();

    /** The current step, with enough of it left that the check below cannot land in the next one. */
    private static long now() throws InterruptedException {
        long intoStep = System.currentTimeMillis() % (PERIOD_SECONDS * 1000);
        if (intoStep > PERIOD_SECONDS * 1000 - 2000) {
            Thread.sleep(2500);
        }
        return System.currentTimeMillis() / 1000 / PERIOD_SECONDS;
    }

    private String codeFor(long step) throws Exception {
        return new DefaultCodeGenerator().generate(secret, step);
    }

    @RepeatedTest(3)
    void aCodeResolvesToItsOwnStep() throws Exception {
        long step = now();

        assertEquals(step, totp.matchingStep(secret, codeFor(step)));
    }

    @Test
    void oneStepEitherSideIsAccepted() throws Exception {
        long step = now();

        assertEquals(step - 1, totp.matchingStep(secret, codeFor(step - 1)));
        assertEquals(step + 1, totp.matchingStep(secret, codeFor(step + 1)));
    }

    @Test
    void aCodeOutsideTheWindowIsNot() throws Exception {
        long step = now();

        assertNull(totp.matchingStep(secret, codeFor(step - 3)));
        assertNull(totp.matchingStep(secret, codeFor(step + 3)));
    }

    @Test
    void spacesAroundTheCodeAreForgiven() throws Exception {
        assertNotNull(totp.matchingStep(secret, " " + codeFor(now()) + " "));
    }

    @Test
    void missingInputMatchesNothing() throws Exception {
        assertNull(totp.matchingStep(null, "123456"));
        assertNull(totp.matchingStep(secret, null));
        assertNull(totp.matchingStep(secret, "not-a-code"));
    }
}
