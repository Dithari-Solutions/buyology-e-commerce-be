package com.buyology.ecommerce.config;

import com.buyology.ecommerce.infrastructure.config.SecurityConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP WebSocket configuration for real-time customer-facing features:
 * <ul>
 *   <li>Courier location tracking — customers subscribe to
 *       {@code /topic/orders/{orderId}/location}</li>
 *   <li>Order status updates — customers subscribe to
 *       {@code /topic/orders/{orderId}/status}</li>
 *   <li>Customer ↔ courier chat — customers subscribe to
 *       {@code /user/queue/chat/{deliveryOrderId}}</li>
 * </ul>
 *
 * <p>Clients authenticate by sending the JWT access token in the STOMP
 * {@code CONNECT} frame's {@code Authorization} header. {@link StompAccessInterceptor} checks that and
 * every later frame, and sets the {@code users.id} as the session principal so that
 * {@code convertAndSendToUser(userId, ...)} routing works.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WebSocketConfig.class);

    @Value("${app.cors.allowed-origins:http://localhost:3000,http://localhost:5173,http://localhost:8080}")
    private String allowedOriginsCsv;

    private final StompAccessInterceptor stompAccessInterceptor;

    public WebSocketConfig(StompAccessInterceptor stompAccessInterceptor) {
        this.stompAccessInterceptor = stompAccessInterceptor;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        log.info("[WS] Registering STOMP endpoints: /ws (SockJS) and /ws-native (Raw)");
        // The same list as the rest of the API. The CORS filter already holds the handshake to it, so
        // this cannot refuse a client that was getting through. A client sending no Origin is not a
        // web page and passes both, as native sockets may.
        String[] allowedOrigins = SecurityConfig.resolveAllowedOrigins(allowedOriginsCsv).toArray(String[]::new);

        // SockJS transport for web browsers (ChatPanel.tsx uses sockjs-client)
        registry.addEndpoint("/ws")
                .setAllowedOrigins(allowedOrigins)
                .withSockJS();

        // Raw WebSocket for React Native mobile (no SockJS framing — @stomp/stompjs native)
        registry.addEndpoint("/ws-native")
                .setAllowedOrigins(allowedOrigins);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        log.info("[WS] Configuring message broker with heartbeats (10s) and task scheduler");
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{10000, 10000})
                .setTaskScheduler(heartbeatScheduler());
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Primary
    @Bean
    public TaskScheduler heartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ws-heartbeat-");
        scheduler.initialize();
        return scheduler;
    }

    @Override
    public void configureWebSocketTransport(org.springframework.web.socket.config.annotation.WebSocketTransportRegistration registration) {
        // Increase buffer sizes to handle larger JWT tokens in headers
        registration.setMessageSizeLimit(128 * 1024); // 128 KB
        registration.setSendBufferSizeLimit(512 * 1024); // 512 KB
        registration.setSendTimeLimit(20000); // 20 seconds
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompAccessInterceptor);
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompAccessInterceptor.deliveryCheck());
    }
}
