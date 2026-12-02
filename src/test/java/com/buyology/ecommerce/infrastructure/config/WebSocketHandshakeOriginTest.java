package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The WebSocket endpoints share the CORS allowlist, and this is why that is safe for clients already in
 * the field: the CORS filter runs on the handshake too, so an origin off the list never reached the
 * WebSocket handler in the first place. Holding the handler to the same list refuses nobody new.
 *
 * <p>It also shows what the app depends on. React Native on Android sends the API's own host as its
 * Origin (WebSocketModule.kt), and behind a TLS-terminating proxy the backend sees plain http, so that is
 * a cross-origin request here. It only passes if {@code https://api.buyology.online} is on the list.
 */
class WebSocketHandshakeOriginTest {

    @Configuration(proxyBeanMethods = false)
    static class Repositories {
        @Bean TokenService tokenService() { return mock(TokenService.class); }
        @Bean AuthCredentialRepository authCredentialRepository() { return mock(AuthCredentialRepository.class); }
        @Bean UserRepository userRepository() { return mock(UserRepository.class); }
        @Bean UserRoleRepository userRoleRepository() { return mock(UserRoleRepository.class); }
        @Bean RolePermissionRepository rolePermissionRepository() { return mock(RolePermissionRepository.class); }
        @Bean UserPermissionRepository userPermissionRepository() { return mock(UserPermissionRepository.class); }
    }

    private interface Check {
        void against(MockMvc mvc) throws Exception;
    }

    private void withAllowlist(String allowlist, Check check) {
        new WebApplicationContextRunner()
                .withUserConfiguration(Repositories.class, SecurityConfig.class)
                .withConfiguration(AutoConfigurations.of(DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class, SecurityAutoConfiguration.class))
                .withPropertyValues("app.cors.allowed-origins=" + allowlist)
                .run(context -> check.against(MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                        .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                        .build()));
    }

    /** A handshake as the backend sees it behind the proxy: plain http, the public host name. */
    private static int handshake(MockMvc mvc, String path, String origin) throws Exception {
        var request = get("http://api.buyology.online" + path)
                .header("Upgrade", "websocket")
                .header("Connection", "Upgrade");
        if (origin != null) {
            request.header("Origin", origin);
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    @Test
    void anOriginOffTheListNeverReachesTheWebSocketHandler() {
        withAllowlist("https://dashboard.buyology.online", mvc -> {
            assertEquals(403, handshake(mvc, "/ws-native", "https://evil.example"));
            assertEquals(403, handshake(mvc, "/ws/info", "https://evil.example"));
        });
    }

    @Test
    void anOriginOnTheListGetsThroughTheFilter() {
        withAllowlist("https://dashboard.buyology.online", mvc -> {
            // 404 is the empty test app behind the filter, so the handshake got past it.
            assertEquals(404, handshake(mvc, "/ws-native", "https://buyology.online"));
            assertEquals(404, handshake(mvc, "/ws-native", "https://dashboard.buyology.online"));
        });
    }

    @Test
    void noOriginIsNotACorsRequest() {
        withAllowlist("https://dashboard.buyology.online",
                mvc -> assertEquals(404, handshake(mvc, "/ws-native", null)));
    }

    @Test
    void theMobileAppsOriginNeedsToBeOnTheListBehindTheProxy() {
        withAllowlist("https://dashboard.buyology.online",
                mvc -> assertEquals(403, handshake(mvc, "/ws-native", "https://api.buyology.online")));
        withAllowlist("https://dashboard.buyology.online,https://api.buyology.online",
                mvc -> assertEquals(404, handshake(mvc, "/ws-native", "https://api.buyology.online")));
    }
}
