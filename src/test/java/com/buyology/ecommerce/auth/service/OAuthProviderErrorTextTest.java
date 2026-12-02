package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.dto.FacebookOAuthRequest;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.infrastructure.config.FacebookProperties;
import com.buyology.ecommerce.infrastructure.config.SnapchatProperties;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * What a sign-in provider tells us about a failed exchange is for us, not for the visitor.
 *
 * <p>These bodies name the client id and the reason the exchange was refused, and they used to reach
 * the API response whole. The 400 is unchanged: clients only ever read it as "sign-in failed".
 */
class OAuthProviderErrorTextTest {

    private static final String PROVIDER_BODY =
            "{\"error\":\"invalid_client\",\"error_description\":\"client 77aa-internal is disabled\"}";

    private final RestTemplate rest = new RestTemplate();
    private final UserRepository users = mock(UserRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);

    @BeforeEach
    void providerRefuses() {
        MockRestServiceServer.bindTo(rest).ignoreExpectOrder(true).build()
                .expect(anything())
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON).body(PROVIDER_BODY));
    }

    private static void assertGenericWithReference(IllegalArgumentException e) {
        assertFalse(e.getMessage().contains("77aa-internal"), e.getMessage());
        assertFalse(e.getMessage().contains("invalid_client"), e.getMessage());
        assertTrue(e.getMessage().matches(".*[0-9A-F]{8}.*"), "support needs a reference: " + e.getMessage());
    }

    @Test
    void googleKeepsItsReasonToItself() {
        GoogleOAuthService google = new GoogleOAuthService(rest, users, credentials, new ObjectMapper());
        ReflectionTestUtils.setField(google, "clientId", "client");
        ReflectionTestUtils.setField(google, "clientSecret", "secret");
        ReflectionTestUtils.setField(google, "redirectUri", "https://buyology.online/oauth2/redirect");

        assertGenericWithReference(assertThrows(IllegalArgumentException.class,
                () -> google.processGoogleOAuth("code")));
    }

    @Test
    void facebookKeepsItsReasonToItself() {
        FacebookProperties properties = new FacebookProperties();
        properties.setAppId("app");
        properties.setAppSecret("secret");
        properties.setRedirectUri("https://buyology.online/oauth2/redirect");
        FacebookOAuthService facebook = new FacebookOAuthService(properties, rest, users, credentials);
        FacebookOAuthRequest request = new FacebookOAuthRequest();
        request.setCode("code");

        assertGenericWithReference(assertThrows(IllegalArgumentException.class,
                () -> ReflectionTestUtils.invokeMethod(facebook, "exchangeCodeForToken", request)));
    }

    @Test
    void snapchatKeepsItsReasonToItself() {
        SnapchatProperties properties = new SnapchatProperties();
        properties.setClientId("client");
        properties.setClientSecret("secret");
        SnapchatOAuthService snapchat = new SnapchatOAuthService(properties, rest, users, credentials);

        assertGenericWithReference(assertThrows(IllegalArgumentException.class,
                () -> ReflectionTestUtils.invokeMethod(snapchat, "exchangeCodeForToken",
                        "code", "verifier", "https://buyology.online/oauth2/redirect")));
    }
}
