package com.buyology.ecommerce.config;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides who may connect, what they may listen to and where they may send, on every client frame.
 *
 * <p>Refusing a frame throws, which sends the client an ERROR frame and closes the socket. The whole
 * surface is the four destinations below, which are everything the mobile app and the storefront use:
 * the order topics are checked against the order's owner, and a chat destination is safe as it stands,
 * because {@code /user/queue/...} resolves per session and delivers a user only their own messages. Any
 * other destination, a wildcard or a raw {@code /queue} path above all, is refused.
 *
 * <p>A socket can stay open for hours after the sign-in that opened it, so its account is checked again
 * on every frame it sends and, through {@link #deliveryCheck}, every frame it is sent: a password reset,
 * a suspension or a deactivated login closes it. The token's own expiry does not. The installed app
 * reconnects chat with the token it first connected with, and refreshes only on an HTTP 401, so closing
 * a socket at expiry would stop chat and live tracking for honest customers until a new app release.
 */
@Component
public class StompAccessInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StompAccessInterceptor.class);

    private static final String ID = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final Pattern ORDER_TOPIC = Pattern.compile("/topic/orders/(" + ID + ")/(?:status|location)");
    private static final Pattern CHAT_QUEUE = Pattern.compile("/user/queue/chat/" + ID);
    private static final Pattern CHAT_SEND = Pattern.compile("/app/chat/" + ID + "/send");

    private final TokenService tokenService;
    private final AuthCredentialRepository authCredentialRepository;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;

    /** What let each open socket in. Frames are checked against the account as it stands now. */
    private final Map<String, Grant> sessions = new ConcurrentHashMap<>();

    private record Grant(UUID credentialId, int tokenVersion) {
    }

    public StompAccessInterceptor(TokenService tokenService,
                                  AuthCredentialRepository authCredentialRepository,
                                  UserRepository userRepository,
                                  OrderRepository orderRepository) {
        this.tokenService = tokenService;
        this.authCredentialRepository = authCredentialRepository;
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        try {
            return authorize(message);
        } catch (MessageDeliveryException refused) {
            throw refused;
        } catch (RuntimeException e) {
            // Passing the frame through here would let any failure in these checks open the door.
            log.error("[WS] Refusing a frame after an unexpected error", e);
            throw new MessageDeliveryException(message, "STOMP frame rejected");
        }
    }

    /**
     * For the channel frames leave by. A socket that only listens sends nothing but heartbeats, and may
     * have turned those off, so the frame going to it is the one place it can always be stopped. The
     * ERROR frame put in its place tells the client why, and sending one closes the socket.
     */
    public ChannelInterceptor deliveryCheck() {
        return new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                MessageHeaders headers = message.getHeaders();
                if (SimpMessageHeaderAccessor.getMessageType(headers) != SimpMessageType.MESSAGE) {
                    return message;
                }
                String sessionId = SimpMessageHeaderAccessor.getSessionId(headers);
                if (accountStillGood(sessionId)) {
                    return message;
                }
                log.info("[WS] Closing session {}: its account has changed since it connected", sessionId);
                StompHeaderAccessor error = StompHeaderAccessor.create(StompCommand.ERROR);
                error.setMessage("Session ended");
                error.setSessionId(sessionId);
                return MessageBuilder.createMessage(new byte[0], error.getMessageHeaders());
            }
        };
    }

    private Message<?> authorize(Message<?> message) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message; // a heartbeat, which has no command and can do nothing
        }

        // By message type, not command: STOMP is the standard alternative to CONNECT, and Spring treats
        // the two alike. Checking only CONNECT let anyone in by sending that one word instead.
        if (accessor.getMessageType() == SimpMessageType.CONNECT) {
            accessor.setUser(authenticate(message, accessor));
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (command == StompCommand.DISCONNECT) {
            // Spring sends one of these however the socket went, so this is what empties the map.
            sessions.remove(accessor.getSessionId());
            return message;
        }

        Principal user = accessor.getUser();
        if (user == null) {
            throw refused(message, "not authenticated");
        }
        if (!accountStillGood(accessor.getSessionId())) {
            log.info("[WS] Refused a frame on session {}: its account has changed", accessor.getSessionId());
            throw refused(message, "session ended");
        }
        if (command == StompCommand.SUBSCRIBE && !maySubscribe(user, accessor.getDestination())) {
            log.warn("[WS] SUBSCRIBE refused for user {}", user.getName());
            throw refused(message, "subscription not allowed");
        }
        if (command == StompCommand.SEND && !maySend(accessor.getDestination())) {
            log.warn("[WS] SEND refused for user {}", user.getName());
            throw refused(message, "destination not allowed");
        }
        return message;
    }

    private Principal authenticate(Message<?> message, StompHeaderAccessor accessor) {
        // Names only: the values include the customer's live bearer token.
        log.info("[WS] STOMP CONNECT - header names: {}", accessor.toNativeHeaderMap().keySet());
        String authorization = accessor.getFirstNativeHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            log.warn("[WS] STOMP CONNECT refused: no Bearer token");
            throw refused(message, "missing or invalid Authorization Bearer token");
        }
        Grant grant = grantFor(authorization.substring(7).trim());
        UUID userId = grant == null ? null : accountFor(grant);
        if (userId == null) {
            log.warn("[WS] STOMP CONNECT refused: invalid token or unusable account");
            throw refused(message, "invalid or expired token");
        }
        sessions.put(accessor.getSessionId(), grant);
        log.debug("[WS] STOMP CONNECT authenticated user {}", userId);
        return new UsernamePasswordAuthenticationToken(
                userId, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    private Grant grantFor(String token) {
        if (!tokenService.validateAccessToken(token)) {
            return null;
        }
        UUID credentialId = tokenService.getAuthCredentialId(token);
        return credentialId == null ? null : new Grant(credentialId, tokenService.getTokenVersion(token));
    }

    private boolean accountStillGood(String sessionId) {
        Grant grant = sessionId == null ? null : sessions.get(sessionId);
        return grant != null && accountFor(grant) != null;
    }

    /**
     * The account a token speaks for, or null, with the HTTP filter's inactive, password-reset and
     * suspended checks. The principal has to be the {@code users.id}, because that is what
     * {@code convertAndSendToUser} routes on.
     */
    private UUID accountFor(Grant grant) {
        AuthCredentials credentials = authCredentialRepository.findById(grant.credentialId()).orElse(null);
        if (credentials == null || !Boolean.TRUE.equals(credentials.getIsActive())
                || grant.tokenVersion() != credentials.getTokenVersion()) {
            return null;
        }
        var user = userRepository.findById(credentials.getUserId());
        if (user.isEmpty() || "SUSPENDED".equals(user.get().getStatus())) {
            return null;
        }
        return credentials.getUserId();
    }

    private boolean maySubscribe(Principal user, String destination) {
        if (destination == null) {
            return false;
        }
        Matcher orderTopic = ORDER_TOPIC.matcher(destination);
        if (orderTopic.matches()) {
            return orderRepository.existsByIdAndUserId(
                    UUID.fromString(orderTopic.group(1)), UUID.fromString(user.getName()));
        }
        return CHAT_QUEUE.matcher(destination).matches();
    }

    private static boolean maySend(String destination) {
        return destination != null && CHAT_SEND.matcher(destination).matches();
    }

    private static MessageDeliveryException refused(Message<?> message, String reason) {
        return new MessageDeliveryException(message, "STOMP frame rejected: " + reason);
    }
}
