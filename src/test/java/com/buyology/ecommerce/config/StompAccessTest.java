package com.buyology.ecommerce.config;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.chat.controller.ChatWebSocketController;
import com.buyology.ecommerce.chat.service.ChatService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.websocket.servlet.WebSocketMessagingAutoConfiguration;
import org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Who can connect, listen and send, proved with real STOMP frames over a real socket.
 *
 * <p>The token check used to run only on the CONNECT command. {@code STOMP} is the standard alternative
 * to it and Spring treats it as a connect, so sending that word instead got an anonymous session, and
 * nothing checked SUBSCRIBE or SEND: anyone could watch {@code /topic/**} and push forged frames at a
 * customer's app. Only the repositories are mocked here. The token, the broker, the interceptor and the
 * transport are the production ones, and frames are written by hand so the test can send what a real
 * client library would refuse to. The destinations are the ones the mobile app and the storefront use.
 */
@SpringBootTest(classes = StompAccessTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                // Long enough that jjwt signs with HS512, as it would with a long production secret.
                "jwt.secret=" + StompAccessTest.SECRET,
                "app.cors.allowed-origins=https://dashboard.buyology.online"})
class StompAccessTest {

    static final String SECRET =
            "unit-test-signing-secret-which-is-long-enough-for-hs512-1234567890-1234567890-1234567890";

    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofMillis(400);

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class,
            ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
            JacksonAutoConfiguration.class, WebSocketServletAutoConfiguration.class,
            WebSocketMessagingAutoConfiguration.class})
    @Import({WebSocketConfig.class, StompAccessInterceptor.class, ChatWebSocketController.class})
    static class App {
        @Bean AuthCredentialRepository authCredentialRepository() { return mock(AuthCredentialRepository.class); }
        @Bean UserRepository userRepository() { return mock(UserRepository.class); }
        @Bean OrderRepository orderRepository() { return mock(OrderRepository.class); }
        @Bean ChatService chatService() { return mock(ChatService.class); }
        @Bean TokenService tokenService() {
            return new TokenService(mock(RefreshTokenRepository.class), mock(UserRoleRepository.class),
                    mock(RolePermissionRepository.class), mock(UserPermissionRepository.class),
                    SECRET, "buyology-ecommerce-service", 60, 30, false, 120);
        }
    }

    @LocalServerPort int port;
    @Autowired TokenService tokens;
    @Autowired AuthCredentialRepository credentials;
    @Autowired UserRepository users;
    @Autowired OrderRepository orders;
    @Autowired ChatService chat;
    @Autowired SimpMessagingTemplate messaging;
    @Autowired StompAccessInterceptor interceptor;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Stomp> open = new ArrayList<>();

    private final UUID order = UUID.randomUUID();
    private final UUID deliveryOrder = UUID.randomUUID();
    private AuthCredentials customer;
    private AuthCredentials stranger;

    @BeforeEach
    void aCustomerWithAnOrderAndAStrangerWithout() {
        reset(credentials, users, orders, chat);
        customer = account("ACTIVE", true);
        stranger = account("ACTIVE", true);
        when(orders.existsByIdAndUserId(order, customer.getUserId())).thenReturn(true);
        Order chatOrder = new Order();
        org.springframework.test.util.ReflectionTestUtils.setField(chatOrder, "id", order);
        when(orders.findByDeliveryOrderId(deliveryOrder)).thenReturn(Optional.of(chatOrder));
    }

    @AfterEach
    void closeSockets() {
        open.forEach(Stomp::abort);
    }

    private AuthCredentials account(String status, boolean active) {
        AuthCredentials credential = new AuthCredentials();
        credential.setId(UUID.randomUUID());
        credential.setUserId(UUID.randomUUID());
        credential.setIsActive(active);
        Users user = new Users();
        user.setId(credential.getUserId());
        user.setUserType(Users.UserType.CUSTOMER);
        user.setStatus(status);
        when(credentials.findById(credential.getId())).thenReturn(Optional.of(credential));
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        return credential;
    }

    private String tokenFor(AuthCredentials credential) {
        return tokens.generateAccessToken(credential, "mobile");
    }

    private static String frame(String command, String... headers) {
        return frameWithBody(command, "", headers);
    }

    private static String frameWithBody(String command, String body, String... headers) {
        StringBuilder frame = new StringBuilder(command).append('\n');
        for (String header : headers) {
            frame.append(header).append('\n');
        }
        return frame.append('\n').append(body).append('\0').toString();
    }

    private static String connect(String command, String token) {
        return token == null
                ? frame(command, "accept-version:1.2", "host:localhost", "heart-beat:0,0")
                : frame(command, "accept-version:1.2", "host:localhost", "heart-beat:0,0",
                        "Authorization:Bearer " + token, "X-Client-Type:MOBILE");
    }

    private static String subscribe(String destination) {
        return frame("SUBSCRIBE", "id:sub-0", "destination:" + destination);
    }

    private static String send(String destination, String body) {
        return frameWithBody("SEND", body, "destination:" + destination, "content-type:application/json");
    }

    /** One raw socket, and every frame the server sent it. */
    private final class Stomp implements WebSocket.Listener {
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();
        private WebSocket socket;

        Stomp open(String path, String origin) {
            WebSocket.Builder builder = http.newWebSocketBuilder();
            if (origin != null) {
                builder.header("Origin", origin);
            }
            socket = builder.buildAsync(URI.create("ws://localhost:" + port + path), this).join();
            StompAccessTest.this.open.add(this);
            return this;
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                frames.add(partial.toString());
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(-1);
        }

        void write(String frame) {
            socket.sendText(frame, true).join();
        }

        String next() throws InterruptedException {
            String frame = frames.poll(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            assertNotNull(frame, "no frame arrived");
            return frame;
        }

        void abort() {
            socket.abort();
        }
    }

    private Stomp nativeSocket() {
        return new Stomp().open("/ws-native", null);
    }

    private Stomp connected(AuthCredentials credential) throws Exception {
        Stomp stomp = nativeSocket();
        stomp.write(connect("CONNECT", tokenFor(credential)));
        assertTrue(stomp.next().startsWith("CONNECTED"));
        return stomp;
    }

    /**
     * The close is the refusal. The ERROR frame before it is a courtesy that can be lost: Spring closes
     * straight after sending it, and a frame queued behind another thread's write then goes unsent. On
     * JDK 17 under Linux that was about one run in six of the wildcard test below, with the socket
     * closed each time, so requiring the frame only failed the build.
     */
    private void assertRefused(Stomp stomp, String what) throws Exception {
        assertNotNull(stomp.closed.get(WAIT.toMillis(), TimeUnit.MILLISECONDS), what + ": the socket must close");
        String lastFrame = stomp.frames.poll();
        assertTrue(lastFrame == null || lastFrame.startsWith("ERROR"), what + ": " + lastFrame);
    }

    /**
     * The broker registers a subscription on another thread, and offers no receipt to wait for, so this
     * publishes until the first delivery. A refused subscription never gets one.
     */
    private String firstDelivery(Stomp stomp, Runnable publish) throws Exception {
        long giveUp = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < giveUp) {
            publish.run();
            String frame = stomp.frames.poll(50, TimeUnit.MILLISECONDS);
            if (frame != null) {
                return frame;
            }
        }
        return fail("nothing was delivered");
    }

    /** Waits out anything still in flight from the retries in {@link #firstDelivery}. */
    private void drain(Stomp stomp) throws Exception {
        while (stomp.frames.poll(QUIET.toMillis(), TimeUnit.MILLISECONDS) != null) {
            // keep going until the socket has been quiet for a moment
        }
    }

    private String statusTopic() {
        return "/topic/orders/" + order + "/status";
    }

    private void publishStatus() {
        messaging.convertAndSend(statusTopic(), Map.of("status", "IN_TRANSIT"));
    }

    // ── Connecting ───────────────────────────────────────────────────────────────────────────────

    @Test
    void aStompFrameWithNoTokenIsRefused() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(connect("STOMP", null));

        assertRefused(stomp, "STOMP with no token");
    }

    @Test
    void aConnectFrameWithNoTokenIsRefused() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(connect("CONNECT", null));

        assertRefused(stomp, "CONNECT with no token");
    }

    @Test
    void theSockJsEndpointChecksTheSameWay() throws Exception {
        Stomp stomp = new Stomp().open("/ws/websocket", null);

        stomp.write(connect("STOMP", null));

        assertRefused(stomp, "STOMP over /ws");
    }

    @Test
    void anUnsignedTokenIsRefused() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(connect("CONNECT", "not.a.token"));

        assertRefused(stomp, "garbage token");
    }

    @Test
    void aStompFrameWithAGoodTokenConnectsJustLikeConnect() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(connect("STOMP", tokenFor(customer)));

        assertTrue(stomp.next().startsWith("CONNECTED"));
    }

    @Test
    void aTokenSignedWithALongSecretConnects() throws Exception {
        // The old check recomputed HS256 by hand, but jjwt picks the algorithm from the key length,
        // so every real token failed the signature check once the secret passed 48 bytes.
        assertTrue(tokenFor(customer).startsWith("eyJhbGciOiJIUzUxMiJ9"), "this secret should give HS512");

        connected(customer);
    }

    @Test
    void aSuspendedAccountIsRefused() throws Exception {
        AuthCredentials suspended = account("SUSPENDED", true);
        Stomp stomp = nativeSocket();

        stomp.write(connect("CONNECT", tokenFor(suspended)));

        assertRefused(stomp, "suspended account");
    }

    @Test
    void anInactiveLoginIsRefused() throws Exception {
        AuthCredentials inactive = account("ACTIVE", false);
        Stomp stomp = nativeSocket();

        stomp.write(connect("CONNECT", tokenFor(inactive)));

        assertRefused(stomp, "inactive login");
    }

    @Test
    void aTokenFromBeforeAPasswordResetIsRefused() throws Exception {
        String beforeTheReset = tokenFor(customer);
        customer.setTokenVersion(1);
        Stomp stomp = nativeSocket();

        stomp.write(connect("CONNECT", beforeTheReset));

        assertRefused(stomp, "token older than the reset");
    }

    // ── Frames from a session that never authenticated ───────────────────────────────────────────

    @Test
    void subscribingWithoutConnectingIsRefused() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(subscribe(statusTopic()));

        assertRefused(stomp, "SUBSCRIBE before CONNECT");
    }

    @Test
    void sendingWithoutConnectingIsRefused() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(send(statusTopic(), "{\"status\":\"DELIVERED\"}"));

        assertRefused(stomp, "SEND before CONNECT");
    }

    @Test
    void subscribingToAChatQueueWithoutConnectingIsRefused() throws Exception {
        // The one destination that needs no ownership lookup, so nothing but the session check stops it.
        Stomp stomp = nativeSocket();

        stomp.write(subscribe("/user/queue/chat/" + deliveryOrder));

        assertRefused(stomp, "chat SUBSCRIBE before CONNECT");
    }

    @Test
    void sendingToTheChatRouteWithoutConnectingIsRefused() throws Exception {
        Stomp stomp = nativeSocket();

        stomp.write(send("/app/chat/" + deliveryOrder + "/send",
                "{\"messageType\":\"TEXT\",\"content\":\"hello\",\"clientType\":\"MOBILE\"}"));

        assertRefused(stomp, "chat SEND before CONNECT");
        verify(chat, never()).sendFromCustomer(any(), any(), any(), any());
    }

    // ── What the clients really do ───────────────────────────────────────────────────────────────

    @Test
    void theMobileAppGetsItsOrderStatus() throws Exception {
        // features/orders/order-socket.ts, use-order-updates.ts
        Stomp app = connected(customer);

        app.write(subscribe("/topic/orders/" + order + "/status"));

        assertTrue(firstDelivery(app, this::publishStatus).startsWith("MESSAGE"));
    }

    @Test
    void theMobileAppGetsTheCourierLocation() throws Exception {
        // order-tracking-map.tsx through use-order-updates.ts
        Stomp app = connected(customer);

        app.write(subscribe("/topic/orders/" + order + "/location"));

        String delivered = firstDelivery(app, () -> messaging.convertAndSend(
                "/topic/orders/" + order + "/location", Map.of("latitude", 25.2, "longitude", 55.3)));
        assertTrue(delivered.startsWith("MESSAGE"));
    }

    @Test
    void theStorefrontWorksOverItsOwnEndpoint() throws Exception {
        // OrderDetailPage.tsx, LiveTrackingMap.tsx and ChatPanel.tsx use /ws through SockJS.
        Stomp browser = new Stomp().open("/ws/websocket", null);
        browser.write(connect("CONNECT", tokenFor(customer)));
        assertTrue(browser.next().startsWith("CONNECTED"));

        browser.write(subscribe(statusTopic()));

        assertTrue(firstDelivery(browser, this::publishStatus).startsWith("MESSAGE"));
    }

    @Test
    void chatReachesTheSignedInUser() throws Exception {
        // features/chat/websocket-service.ts and ChatPanel.tsx
        Stomp app = connected(customer);

        app.write(subscribe("/user/queue/chat/" + deliveryOrder));

        String delivered = firstDelivery(app, () -> messaging.convertAndSendToUser(
                customer.getUserId().toString(), "/queue/chat/" + deliveryOrder, Map.of("content", "hello")));
        assertTrue(delivered.startsWith("MESSAGE"));
    }

    @Test
    void aChatMessageReachesTheChatService() throws Exception {
        Stomp app = connected(customer);

        app.write(send("/app/chat/" + deliveryOrder + "/send",
                "{\"messageType\":\"TEXT\",\"content\":\"hello\",\"clientType\":\"MOBILE\"}"));

        verify(chat, timeout(WAIT.toMillis()))
                .sendFromCustomer(eq(order), eq(deliveryOrder), eq(customer.getUserId()), any());
    }

    @Test
    void unsubscribingAndDisconnectingStillWork() throws Exception {
        Stomp app = connected(customer);
        app.write(subscribe(statusTopic()));
        firstDelivery(app, this::publishStatus);

        drain(app);

        app.write(frame("UNSUBSCRIBE", "id:sub-0"));
        app.write(frame("DISCONNECT", "receipt:bye"));

        assertTrue(app.next().startsWith("RECEIPT"));
    }

    // ── A socket outliving what let it in ────────────────────────────────────────────────────────

    /** A socket that is getting its order's updates, with nothing left in flight. */
    private Stomp listening() throws Exception {
        Stomp app = connected(customer);
        app.write(subscribe(statusTopic()));
        firstDelivery(app, this::publishStatus);
        drain(app);
        return app;
    }

    private void suspend(AuthCredentials credential) {
        Users user = new Users();
        user.setId(credential.getUserId());
        user.setStatus("SUSPENDED");
        when(users.findById(credential.getUserId())).thenReturn(Optional.of(user));
    }

    @Test
    void aPasswordResetEndsASocketThatOnlyListens() throws Exception {
        // Nothing but heartbeats comes up from a socket like this, so the frame going down is the check.
        Stomp app = listening();

        customer.setTokenVersion(1);
        publishStatus();

        assertRefused(app, "socket opened before the reset");
    }

    @Test
    void suspendingTheAccountEndsASocketThatOnlyListens() throws Exception {
        Stomp app = listening();

        suspend(customer);
        publishStatus();

        assertRefused(app, "socket of a suspended account");
    }

    @Test
    void deactivatingTheLoginEndsASocketThatOnlyListens() throws Exception {
        Stomp app = listening();

        customer.setIsActive(false);
        publishStatus();

        assertRefused(app, "socket of an inactive login");
    }

    @Test
    void chatToAUserIsStoppedTheSameWay() throws Exception {
        Stomp app = connected(customer);
        app.write(subscribe("/user/queue/chat/" + deliveryOrder));
        Runnable message = () -> messaging.convertAndSendToUser(
                customer.getUserId().toString(), "/queue/chat/" + deliveryOrder, Map.of("content", "hello"));
        firstDelivery(app, message);
        drain(app);

        customer.setTokenVersion(1);
        message.run();

        assertRefused(app, "chat after the reset");
    }

    @Test
    void aSocketFromBeforeTheResetCannotSubscribeToAnythingNew() throws Exception {
        Stomp app = connected(customer);

        customer.setTokenVersion(1);
        app.write(subscribe(statusTopic()));

        assertRefused(app, "subscribe after the reset");
    }

    @Test
    void aSocketFromBeforeTheResetCannotSendChat() throws Exception {
        Stomp app = connected(customer);

        customer.setTokenVersion(1);
        app.write(send("/app/chat/" + deliveryOrder + "/send", "{\"messageType\":\"TEXT\",\"content\":\"hi\"}"));

        assertRefused(app, "send after the reset");
        verify(chat, never()).sendFromCustomer(any(), any(), any(), any());
    }

    @Test
    void anotherLoginsResetLeavesThisSocketAlone() throws Exception {
        Stomp app = listening();

        stranger.setTokenVersion(1);
        publishStatus();

        assertTrue(app.next().startsWith("MESSAGE"));
    }

    @Test
    void aGoodSessionKeepsGettingEveryFrame() throws Exception {
        Stomp app = listening();

        for (int i = 0; i < 5; i++) {
            publishStatus();
            assertTrue(app.next().startsWith("MESSAGE"));
        }
    }

    @Test
    void whatASocketHeldIsForgottenWhenItGoes() throws Exception {
        Map<?, ?> held = (Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(interceptor, "sessions");
        int before = held.size();
        Stomp app = connected(customer);
        assertEquals(before + 1, held.size());

        app.abort();

        long giveUp = System.nanoTime() + WAIT.toNanos();
        while (held.size() > before && System.nanoTime() < giveUp) {
            Thread.sleep(20);
        }
        assertEquals(before, held.size(), "a socket that vanished must not stay in the map for ever");
    }

    // ── Listening to what is not yours ───────────────────────────────────────────────────────────

    @Test
    void aSignedInStrangerCannotWatchSomeoneElsesOrder() throws Exception {
        Stomp stranger = connected(this.stranger);

        stranger.write(subscribe(statusTopic()));

        assertRefused(stranger, "another customer's order");
    }

    @Test
    void wildcardsAndRawBrokerPathsAreRefused() throws Exception {
        List<String> refused = List.of(
                "/topic/**", "/topic/*", "/topic/orders/**", "/topic/orders/*/status",
                "/topic/orders/" + order + "/**", "/topic/orders/" + order + "/*",
                "/topic/orders/" + order + "/status/", "/topic/orders/" + order + "/anything",
                "/topic/orders/not-a-uuid/status", "/topic/orders/{id}/status",
                "/queue/**", "/queue/chat/" + deliveryOrder, "/queue/chat/" + deliveryOrder + "-user1",
                "/user/queue/**", "/user/queue/chat/*", "/user/queue/chat/**",
                "/user/queue/chat/" + deliveryOrder + "/x",
                "/user/" + stranger.getUserId() + "/queue/chat/" + deliveryOrder,
                "/app/chat/" + deliveryOrder + "/send", "", "/");
        for (String destination : refused) {
            Stomp stomp = connected(customer);
            stomp.write(subscribe(destination));
            assertRefused(stomp, destination);
        }
    }

    @Test
    void aSubscribeWithNoDestinationIsRefused() throws Exception {
        Stomp stomp = connected(customer);

        stomp.write(frame("SUBSCRIBE", "id:sub-0"));

        assertRefused(stomp, "no destination");
    }

    @Test
    void anotherUsersChatIsNotDelivered() throws Exception {
        // /user/queue paths resolve per session, so a stranger subscribing to the same room gets only
        // their own traffic. This is what makes the room id safe to allow without an ownership lookup.
        Stomp stranger = connected(this.stranger);
        stranger.write(subscribe("/user/queue/chat/" + deliveryOrder));
        Stomp owner = connected(customer);
        owner.write(subscribe("/user/queue/chat/" + deliveryOrder));

        firstDelivery(owner, () -> messaging.convertAndSendToUser(
                customer.getUserId().toString(), "/queue/chat/" + deliveryOrder, Map.of("content", "private")));

        assertNull(stranger.frames.poll(QUIET.toMillis(), TimeUnit.MILLISECONDS));
    }

    // ── Sending what is not yours ────────────────────────────────────────────────────────────────

    @Test
    void aClientCannotPublishStraightToTheBroker() throws Exception {
        Stomp owner = connected(customer);
        owner.write(subscribe(statusTopic()));
        firstDelivery(owner, this::publishStatus);
        drain(owner);

        for (String destination : List.of(statusTopic(), "/topic/anything", "/queue/chat/" + deliveryOrder,
                "/user/" + customer.getUserId() + "/queue/chat/" + deliveryOrder)) {
            Stomp forger = connected(stranger);
            forger.write(send(destination, "{\"status\":\"DELIVERED\"}"));
            assertRefused(forger, destination);
        }

        assertNull(owner.frames.poll(QUIET.toMillis(), TimeUnit.MILLISECONDS), "a forged frame reached the customer");
    }

    @Test
    void onlyTheChatRouteAcceptsSends() throws Exception {
        for (String destination : List.of("/app/anything", "/app/chat/not-a-uuid/send",
                "/app/chat/" + deliveryOrder + "/send/extra", "/app/chat/" + deliveryOrder)) {
            Stomp stomp = connected(customer);
            stomp.write(send(destination, "{}"));
            assertRefused(stomp, destination);
        }
    }

    // ── Failing closed ───────────────────────────────────────────────────────────────────────────

    @Test
    void aLookupThatBlowsUpRefusesTheSubscription() throws Exception {
        when(orders.existsByIdAndUserId(any(), any())).thenThrow(new IllegalStateException("database is down"));
        Stomp stomp = connected(customer);

        stomp.write(subscribe(statusTopic()));

        assertRefused(stomp, "ownership lookup failed");
    }

    @Test
    void aLookupThatBlowsUpRefusesTheConnection() throws Exception {
        String token = tokenFor(customer);
        when(credentials.findById(customer.getId())).thenThrow(new IllegalStateException("database is down"));
        Stomp stomp = nativeSocket();

        stomp.write(connect("CONNECT", token));

        assertRefused(stomp, "credential lookup failed");
    }

    // ── Origins ──────────────────────────────────────────────────────────────────────────────────

    private static boolean refusedAtHandshake(CompletionException failure) {
        return failure.getCause() instanceof WebSocketHandshakeException;
    }

    @Test
    void aPageFromAnUnknownSiteCannotOpenASocket() {
        CompletionException failure = assertThrows(CompletionException.class,
                () -> new Stomp().open("/ws-native", "https://evil.example"));

        assertTrue(refusedAtHandshake(failure), String.valueOf(failure.getCause()));
    }

    @Test
    void aPageFromAnUnknownSiteCannotUseSockJsEither() throws Exception {
        HttpResponse<String> info = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ws/info"))
                .header("Origin", "https://evil.example").build(), HttpResponse.BodyHandlers.ofString());

        assertEquals(403, info.statusCode());
    }

    @Test
    void ourOwnSitesCanOpenASocket() throws Exception {
        for (String origin : List.of("https://buyology.online", "https://sa.buyology.online",
                "https://dashboard.buyology.online")) {
            Stomp stomp = new Stomp().open("/ws-native", origin);
            stomp.write(connect("CONNECT", tokenFor(customer)));
            assertTrue(stomp.next().startsWith("CONNECTED"), origin);
        }
    }

    @Test
    void ourOwnSitesCanReachSockJs() throws Exception {
        HttpResponse<String> info = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ws/info"))
                .header("Origin", "https://buyology.online").build(), HttpResponse.BodyHandlers.ofString());

        assertEquals(200, info.statusCode());
    }

    @Test
    void aClientThatSendsNoOriginStillConnects() throws Exception {
        connected(customer);
    }
}
