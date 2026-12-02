package com.buyology.ecommerce.notification.controller;

import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.notification.domain.UserPushToken.DeviceType;
import com.buyology.ecommerce.notification.repository.NotificationHistoryRepository;
import com.buyology.ecommerce.notification.service.PushTokenService;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Registration is tied to the session of the access token it was made with. */
class PushTokenControllerTest {

    private static final String TOKEN = "ExponentPushToken[abc123]";

    private final PushTokenService pushTokens = mock(PushTokenService.class);
    private final TokenService tokens = mock(TokenService.class);
    private final PushTokenController controller =
            new PushTokenController(pushTokens, mock(NotificationHistoryRepository.class), tokens);
    private final UUID user = UUID.randomUUID();

    @Test
    void theRegistrationRemembersTheSessionOfTheBearerToken() {
        UUID session = UUID.randomUUID();
        when(tokens.getSessionId("access-jwt")).thenReturn(session);

        var response = controller.registerToken(user, "Bearer access-jwt",
                new PushTokenController.RegisterTokenRequest(TOKEN, DeviceType.ANDROID));

        assertEquals(200, response.getStatusCode().value());
        verify(pushTokens).register(user, session, TOKEN, DeviceType.ANDROID);
    }

    @Test
    void withoutABearerTokenTheRegistrationNamesNoSession() {
        controller.registerToken(user, null, new PushTokenController.RegisterTokenRequest(TOKEN, DeviceType.IOS));

        verify(pushTokens).register(user, null, TOKEN, DeviceType.IOS);
        verifyNoInteractions(tokens);
    }

    @Test
    void unregisteringGoesThroughTheService() {
        controller.removeToken(user, DeviceType.IOS);

        verify(pushTokens).unregister(user, DeviceType.IOS);
    }

    @Test
    void aTokenLongerThanTheColumnIsRefusedAtTheBoundary() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(new PushTokenController.RegisterTokenRequest(TOKEN, DeviceType.IOS)).isEmpty());
            assertFalse(validator.validate(
                    new PushTokenController.RegisterTokenRequest("x".repeat(513), DeviceType.IOS)).isEmpty());
            assertFalse(validator.validate(new PushTokenController.RegisterTokenRequest(" ", DeviceType.IOS)).isEmpty());
        }
    }
}
