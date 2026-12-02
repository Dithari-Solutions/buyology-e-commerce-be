package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.dto.FacebookOAuthRequest;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.FacebookOAuthService;
import com.buyology.ecommerce.auth.service.GoogleOAuthService;
import com.buyology.ecommerce.payment.service.PaymobClient;
import com.buyology.ecommerce.user.config.GoogleMapsProperties;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.buyology.ecommerce.user.service.GeocodingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Each outbound call that takes a token, key or personal value in its URL, with no metric filter in
 * place, so this is the primary fix on its own: the value travels as a URI variable and stays out of
 * the scrape. {@link HttpClientMetricsConfigTest} covers the second line.
 *
 * <p>The exact request URLs matter as much as the scrape. A concatenated URL is a URI template to
 * RestTemplate, so a crafted value could add parameters or break the call, and a URL encoded before it
 * got there was encoded twice.
 */
class OutboundUrlSecretsTest {

    private static final String GOOGLE_CLAIMS = """
            {"aud":"web-client","iss":"https://accounts.google.com","exp":"%d","email_verified":"true",
             "sub":"google-user","email":"customer@example.com"}""".formatted(System.currentTimeMillis() / 1000 + 300);

    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    private final RestTemplate rest = new RestTemplate();
    private final UserRepository users = mock(UserRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private MockRestServiceServer server;

    @BeforeEach
    void instrument() {
        ObservationRegistry observations = ObservationRegistry.create();
        observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(registry));
        rest.setObservationRegistry(observations);
        server = MockRestServiceServer.bindTo(rest).build();
        when(credentials.findByProviderAndProviderUserId(any(), any())).thenReturn(Optional.empty());
        when(users.save(any())).thenAnswer(call -> { Users user = call.getArgument(0); user.setId(UUID.randomUUID()); return user; });
        when(credentials.save(any())).thenAnswer(call -> call.<AuthCredentials>getArgument(0));
    }

    private GoogleOAuthService google() {
        GoogleOAuthService service = new GoogleOAuthService(rest, users, credentials, new ObjectMapper());
        ReflectionTestUtils.setField(service, "clientId", "web-client");
        return service;
    }

    private FacebookOAuthService facebook() {
        FacebookProperties properties = new FacebookProperties();
        properties.setAppId("1234");
        properties.setAppSecret("fb-app-secret");
        properties.setRedirectUri("https://buyology.online/auth/facebook");
        return new FacebookOAuthService(properties, rest, users, credentials);
    }

    @Test
    void googleIdTokenStaysOutOfTheMetrics() {
        server.expect(requestTo("https://oauth2.googleapis.com/tokeninfo?id_token=header.claims.signature"))
                .andRespond(withSuccess(GOOGLE_CLAIMS, MediaType.APPLICATION_JSON));

        google().processGoogleNativeIdToken("header.claims.signature");

        server.verify();
        String scrape = registry.scrape();
        assertTrue(scrape.contains("uri=\"/tokeninfo?id_token={idToken}\""), scrape);
        assertFalse(scrape.contains("claims.signature"));
    }

    @Test
    void aCraftedGoogleTokenCannotAddParametersOrBreakTheCall() {
        // Concatenated, the first of these sent a second parameter to tokeninfo, and the braces in the
        // second threw "not enough variable values" from inside RestTemplate.
        server.expect(requestTo("https://oauth2.googleapis.com/tokeninfo?id_token=x%26access_token%3Devil%7Bbrace%7D"))
                .andRespond(withSuccess(GOOGLE_CLAIMS, MediaType.APPLICATION_JSON));

        google().processGoogleNativeIdToken("x&access_token=evil{brace}");

        server.verify();
    }

    @Test
    void facebookCodeExchangeKeepsTheAppSecretAndCodeOutOfTheMetrics() {
        server.expect(requestTo("https://graph.facebook.com/v19.0/oauth/access_token?client_id=1234"
                        + "&client_secret=fb-app-secret&redirect_uri=https://buyology.online/auth/facebook&code=the-code"))
                .andRespond(withSuccess("{\"access_token\":\"user-token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://graph.facebook.com/v19.0/me?fields=id,email,first_name,last_name"))
                .andRespond(withSuccess("{\"id\":\"fb-user\"}", MediaType.APPLICATION_JSON));
        FacebookOAuthRequest request = new FacebookOAuthRequest();
        request.setCode("the-code");

        facebook().processFacebookOAuth(request);

        server.verify();
        String scrape = registry.scrape();
        assertFalse(scrape.contains("fb-app-secret"));
        assertFalse(scrape.contains("the-code"));
    }

    @Test
    void facebookTokenCheckKeepsBothTokensOutOfTheMetricsAndEncodesThePipeOnce() {
        // The app token is "id|secret". Pre-encoded to %7C and then treated as a template, it was
        // encoded again to %257C, so Graph received a token it could not read.
        server.expect(requestTo("https://graph.facebook.com/v19.0/debug_token?input_token=user-token"
                        + "&access_token=1234%7Cfb-app-secret"))
                .andRespond(withSuccess("{\"data\":{\"is_valid\":true,\"app_id\":\"1234\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://graph.facebook.com/v19.0/me?fields=id,email,first_name,last_name"))
                .andRespond(withSuccess("{\"id\":\"fb-user\"}", MediaType.APPLICATION_JSON));
        FacebookOAuthRequest request = new FacebookOAuthRequest();
        request.setAccessToken("user-token");

        facebook().processFacebookOAuth(request);

        server.verify();
        String scrape = registry.scrape();
        assertFalse(scrape.contains("user-token"));
        assertFalse(scrape.contains("fb-app-secret"));
    }

    @Test
    void geocodingKeepsTheAddressAndApiKeyOutOfTheMetrics() {
        GoogleMapsProperties properties = new GoogleMapsProperties();
        properties.setApiKey("maps-key");
        server.expect(requestTo("https://maps.googleapis.com/maps/api/geocode/json"
                        + "?address=Villa%207%20%26%20Sons,%20Dubai&key=maps-key"))
                .andRespond(withSuccess("""
                        {"status":"OK","results":[{"formatted_address":"Dubai",
                         "geometry":{"location":{"lat":25.2,"lng":55.2}}}]}""", MediaType.APPLICATION_JSON));

        new GeocodingService(rest, properties, new ObjectMapper())
                .validateAndGeocode("Villa 7 & Sons", null, "Dubai", null, null, null);

        server.verify();
        String scrape = registry.scrape();
        assertFalse(scrape.contains("Villa"));
        assertFalse(scrape.contains("maps-key"));
    }

    @Test
    void paymobTransactionIdIsOneTagValueRatherThanOneEach() {
        String base = "https://uae.paymob.com";
        server.expect(requestTo(base + "/api/acceptance/transactions/31723298"))
                .andRespond(withSuccess("{\"id\":31723298}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "/api/acceptance/transactions/31723299"))
                .andRespond(withSuccess("{\"id\":31723299}", MediaType.APPLICATION_JSON));
        PaymobClient client = new PaymobClient(rest, new ObjectMapper());

        assertEquals(31723298L, client.getTransaction("secret", "api", base, "31723298").get("id").asLong());
        assertEquals(31723299L, client.getTransaction("secret", "api", base, "31723299").get("id").asLong());

        server.verify();
        assertEquals(1, registry.get("http.client.requests").timers().size());
        assertEquals("/api/acceptance/transactions/{transactionId}",
                registry.get("http.client.requests").timer().getId().getTag("uri"));
    }
}
