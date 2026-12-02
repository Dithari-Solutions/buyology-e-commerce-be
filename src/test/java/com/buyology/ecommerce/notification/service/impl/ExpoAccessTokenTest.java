package com.buyology.ecommerce.notification.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Pushes go to Expo signed with the project's access token when one is set (MOB-04).
 *
 * <p>Unsigned sends only work while the Expo project's "Enhanced push security" is off, and then Expo
 * accepts a send from anyone who knows a device's push token. Signing them is what lets it be turned on.
 */
class ExpoAccessTokenTest {

    private static final String EXPO = "https://exp.host/--/api/v2/push/send";

    private static void send(RestClient client) {
        client.post().uri(EXPO).body("[]").retrieve().body(String.class);
    }

    @Test
    void aConfiguredTokenIsSentAsABearerToken() {
        RestClient.Builder builder = PushNotificationServiceImpl.expoClientBuilder(" expo-token ");
        MockRestServiceServer expo = MockRestServiceServer.bindTo(builder).build();
        expo.expect(requestTo(EXPO)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer expo-token"))
                .andRespond(withSuccess("{\"data\":[]}", org.springframework.http.MediaType.APPLICATION_JSON));

        send(builder.build());

        expo.verify();
    }

    @Test
    void noTokenMeansNoAuthorizationHeader() {
        for (String token : new String[]{null, "", "   "}) {
            RestClient.Builder builder = PushNotificationServiceImpl.expoClientBuilder(token);
            MockRestServiceServer expo = MockRestServiceServer.bindTo(builder).build();
            expo.expect(requestTo(EXPO)).andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                    .andRespond(withSuccess("{\"data\":[]}", org.springframework.http.MediaType.APPLICATION_JSON));

            send(builder.build());

            expo.verify();
        }
    }
}
