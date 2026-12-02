package com.buyology.ecommerce.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Every STOMP CONNECT used to log its headers at INFO, the customer's live bearer token included. */
class WebSocketConnectLoggingTest {

    private static final String TOKEN = "live.bearer-token.value";

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(StompAccessInterceptor.class);
    private Level previous;

    @BeforeEach
    void capture() {
        previous = logger.getLevel();
        logger.setLevel(Level.INFO);
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void release() {
        logger.detachAppender(logs);
        logger.setLevel(previous);
    }

    @Test
    void connectLogsHeaderNamesAndNeverTheirValues() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer " + TOKEN);
        accessor.setNativeHeader("X-Client-Type", "mobile");
        accessor.setLeaveMutable(true);
        Message<byte[]> connect = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        StompAccessInterceptor interceptor = new StompAccessInterceptor(mock(TokenService.class),
                mock(AuthCredentialRepository.class), mock(UserRepository.class), mock(OrderRepository.class));
        try {
            interceptor.preSend(connect, mock(MessageChannel.class));
        } catch (MessageDeliveryException rejected) {
            // A fake token is refused further down; only what was logged on the way matters here.
        }

        String logged = logs.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n"));
        assertFalse(logged.contains(TOKEN), "a bearer token in the log lets its reader act as the customer");
        assertTrue(logged.contains("Authorization"), "which headers arrived is still worth knowing");
    }
}
