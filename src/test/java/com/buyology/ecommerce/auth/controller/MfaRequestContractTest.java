package com.buyology.ecommerce.auth.controller;

import com.buyology.ecommerce.auth.dto.MfaCodeRequest;
import com.buyology.ecommerce.auth.dto.MfaCurrentCodeRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestBody;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** The request bodies the dashboard sends to the two-factor endpoints are the ones they accept. */
class MfaRequestContractTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static Class<?> bodyOf(String method) {
        Method handler = Arrays.stream(MfaController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow();
        return Arrays.stream(handler.getParameters())
                .filter(p -> p.isAnnotationPresent(RequestBody.class))
                .map(Parameter::getType).findFirst().orElseThrow();
    }

    @Test
    void regeneratingRecoveryCodesTakesTheCodeAloneAsTheDashboardSendsIt() {
        // It took the ticket-and-code body, whose required mfaToken a signed-in user does not have.
        assertEquals(MfaCurrentCodeRequest.class, bodyOf("regenerateRecoveryCodes"));
        MfaCurrentCodeRequest body = new MfaCurrentCodeRequest();
        body.setCode("123456");
        assertTrue(validator.validate(body).isEmpty());
        body.setCode(" ");
        assertFalse(validator.validate(body).isEmpty());
    }

    @Test
    void theSignInStepsStillNeedTheTicketAndTheCode() {
        assertEquals(MfaCodeRequest.class, bodyOf("confirmEnrollment"));
        assertEquals(MfaCodeRequest.class, bodyOf("verify"));
        MfaCodeRequest body = new MfaCodeRequest();
        body.setCode("123456");
        assertFalse(validator.validate(body).isEmpty(), "no ticket");
        body.setMfaToken("ticket");
        assertTrue(validator.validate(body).isEmpty());
    }
}
