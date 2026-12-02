package com.buyology.ecommerce.payment.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.payment.domain.PaymentMethodConfig;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.dto.InitiatePaymentRequest;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.repository.PaymentMethodConfigRepository;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.buyology.ecommerce.payment.repository.PaymentWebhookEventRepository;
import com.buyology.ecommerce.user.domain.UserAddress;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserAddressRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Pins what {@code POST /api/payments/initiate} takes from the client and what it does not.
 *
 * <p>The website and the app both send {@code appOrderId} today, and that path charges the order's own
 * total. With no {@code appOrderId} the cart-first branch still charges whatever the client sends,
 * because an older installed build may depend on it. So it is watched and can be switched off, its
 * cart must be the caller's own, and {@link PaidAmountPolicyTest} is what stops a short payment there
 * from going PAID.
 */
class PaymentInitiationGuardTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final UUID cartId = UUID.randomUUID();
    private final UUID addressId = UUID.randomUUID();
    private final Order order = new Order();
    private final Cart cart = new Cart();
    private final UserAddress address = new UserAddress();
    private final InitiatePaymentRequest request = new InitiatePaymentRequest();
    private final OrderRepository orders = mock(OrderRepository.class);

    private Object[] dependencies;
    private ListAppender<ILoggingEvent> logs;

    private PaymentService serviceWith(boolean cartFirstEnabled) throws Exception {
        Constructor<?> ctor = PaymentService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        dependencies = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            dependencies[i] = types[i] == boolean.class ? cartFirstEnabled
                    : types[i] == ObjectMapper.class ? new ObjectMapper()
                    : mock(types[i]);
        }
        @SuppressWarnings("unchecked")
        ObjectProvider<OrderRepository> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(orders);
        // Two ObjectProviders share the type, and only the order one is reached on these paths.
        for (int i = 0; i < types.length; i++) {
            if (types[i] == ObjectProvider.class) dependencies[i] = provider;
        }
        PaymentService service = (PaymentService) ctor.newInstance(dependencies);

        PaymentProvider paymob = new PaymentProvider();
        paymob.setBaseUrl("https://gateway.invalid");
        paymob.setPublicKey("public");
        PaymentMethodConfig config = new PaymentMethodConfig();
        config.setProvider(paymob);
        config.setIntegrationId("123");
        when(dependency(PaymentProviderRepository.class).findFirstByIsActiveTrue()).thenReturn(Optional.of(paymob));
        when(dependency(PaymentMethodConfigRepository.class).findByProviderAndMethodTypeAndIsActiveTrue(any(), any()))
                .thenReturn(Optional.of(config));
        when(dependency(CurrencyExchangeService.class).convert(any(), any(), any()))
                .thenAnswer(call -> call.getArgument(0));
        when(dependency(UserAddressRepository.class).findById(addressId)).thenReturn(Optional.of(address));
        when(dependency(CartRepository.class).findById(cartId)).thenReturn(Optional.of(cart));

        PaymentTransactionRepository transactions = dependency(PaymentTransactionRepository.class);
        when(transactions.save(any(PaymentTransaction.class))).thenAnswer(call -> {
            PaymentTransaction tx = call.getArgument(0);
            if (tx.getId() == null) tx.setId(UUID.randomUUID());
            tx.setMethodConfig(config);
            when(transactions.findById(tx.getId())).thenReturn(Optional.of(tx));
            return tx;
        });
        when(dependency(PaymobClient.class).createIntention(any(), any(), anyLong(), any(), anyInt(), any(),
                any(), any(), any(), any(), any()))
                .thenReturn(new PaymobClient.IntentionResult("intention", "secret", 42L));
        return service;
    }

    private <T> T dependency(Class<T> type) {
        for (Object value : dependencies) if (type.isInstance(value)) return type.cast(value);
        throw new IllegalArgumentException(type.getName());
    }

    @BeforeEach
    void setUp() {
        signedInAs();

        Users owner = new Users();
        owner.setId(userId);
        address.setUser(owner);

        AuthCredentials credential = new AuthCredentials();
        credential.setId(UUID.randomUUID());
        credential.setUserId(userId);
        cart.setId(cartId);
        cart.setAuthCredential(credential);

        ReflectionTestUtils.setField(order, "id", orderId);
        order.setUserId(userId);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        order.setCurrency("AED");
        order.setTotalAmount(new BigDecimal("1000.00"));
        when(orders.findById(orderId)).thenReturn(Optional.of(order));

        request.setCartId(cartId);
        request.setMethodType(PaymentMethodType.CARD);
        request.setAmount(new BigDecimal("990.00"));
        request.setCurrency("AED");
        request.setCustomerId(UUID.randomUUID());
        request.setCustomerEmail("buyer@example.invalid");
        request.setBillingName("A Buyer");

        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(PaymentService.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(PaymentService.class)).detachAppender(logs);
        SecurityContextHolder.clearContext();
    }

    private void signedInAs(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                userId, null, java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList()));
    }

    private void aSignedSuccessIsWaitingOnPaymob() {
        when(dependency(PaymentWebhookEventRepository.class)
                .existsSuccessAwaitingConfirmation(eq(orderId), any(), any(), any())).thenReturn(true);
    }

    @Test
    void aPaidAttemptPaymobHasNotConfirmedYetHoldsBackASecondCharge() throws Exception {
        // Paymob's read API is failing, so the callback could settle nothing: the attempt reads PENDING,
        // the order still offers Pay Again, and the customer's money has already gone once.
        PaymentService service = serviceWith(true);
        request.setAppOrderId(orderId);
        aSignedSuccessIsWaitingOnPaymob();

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.initiatePayment(request));

        assertTrue(refused.getMessage().contains("still confirming"), refused.getMessage());
        assertNoCharge();
    }

    @Test
    void payAgainMeetsTheSameHold() throws Exception {
        PaymentService service = serviceWith(true);
        aSignedSuccessIsWaitingOnPaymob();
        com.buyology.ecommerce.payment.dto.RepayOrderRequest repay = new com.buyology.ecommerce.payment.dto.RepayOrderRequest();
        repay.setMethodType(PaymentMethodType.TABBY);

        assertThrows(IllegalStateException.class, () -> service.repayOrder(orderId, repay));

        assertNoCharge();
    }

    @Test
    void theHoldAsksAboutOpenAttemptsWithinADay() throws Exception {
        PaymentService service = serviceWith(true);
        request.setAppOrderId(orderId);

        service.initiatePayment(request);

        ArgumentCaptor<List<PaymentStatus>> open = ArgumentCaptor.captor();
        ArgumentCaptor<List<String>> waiting = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> since = ArgumentCaptor.captor();
        verify(dependency(PaymentWebhookEventRepository.class)).existsSuccessAwaitingConfirmation(
                eq(orderId), open.capture(), waiting.capture(), since.capture());
        assertEquals(List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING), open.getValue());
        assertEquals(2, waiting.getValue().size());
        assertTrue(Duration.between(since.getValue(), Instant.now()).compareTo(Duration.ofHours(23)) > 0);
    }

    private void assertNoCharge() {
        verify(dependency(PaymobClient.class), never()).createIntention(any(), any(), anyLong(), any(), anyInt(),
                any(), any(), any(), any(), any(), any());
    }

    private long chargedCents() {
        var captured = org.mockito.ArgumentCaptor.forClass(Long.class);
        verify(dependency(PaymobClient.class)).createIntention(any(), any(), captured.capture(), any(), anyInt(),
                any(), any(), any(), any(), any(), any());
        return captured.getValue();
    }

    // ── The cart-first branch ────────────────────────────────────────────────

    @Test
    void anOlderBuildOnTheCartFirstBranchKeepsWorkingAndIsLogged() throws Exception {
        // Nothing in current client source uses this, but an installed app cannot be updated at once,
        // so it is watched for a release before anyone turns it off.
        PaymentService service = serviceWith(true);

        service.initiatePayment(request);

        assertEquals(99000L, chargedCents());
        assertTrue(logs.list.stream().anyMatch(event -> event.getLevel() == Level.WARN
                        && event.getFormattedMessage().contains("Cart-first")
                        && event.getFormattedMessage().contains(cartId.toString())),
                "the owner decides when to close this from these lines");
    }

    @Test
    void switchedOffTheBranchIsRefusedBeforeAnythingIsCharged() throws Exception {
        PaymentService service = serviceWith(false);

        assertThrows(IllegalArgumentException.class, () -> service.initiatePayment(request));

        assertNoCharge();
    }

    @Test
    void switchedOffAnOrderIsStillPaidNormally() throws Exception {
        PaymentService service = serviceWith(false);
        request.setAppOrderId(orderId);

        service.initiatePayment(request);

        assertEquals(100000L, chargedCents(), "the order's total, not the 990 the client sent");
    }

    @Test
    void nobodyCanPayIntoAStrangersCart() throws Exception {
        // The order would have been built for the cart's owner, from a payment somebody else chose.
        PaymentService service = serviceWith(true);
        cart.getAuthCredential().setUserId(UUID.randomUUID());

        assertThrows(AccessDeniedException.class, () -> service.initiatePayment(request));

        assertNoCharge();
    }

    @Test
    void aCartThatDoesNotExistIsRefused() throws Exception {
        PaymentService service = serviceWith(true);
        when(dependency(CartRepository.class).findById(cartId)).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> service.initiatePayment(request));

        assertNoCharge();
    }

    // ── The currency is the order's ──────────────────────────────────────────

    @Test
    void theClientsCurrencyCannotChangeWhatAnOrderCosts() throws Exception {
        // Converted out to a currency the client picked and back again, an order rounded twice, and in
        // a high-value unit the rounding is real money. The order's own currency is all that counts.
        PaymentService service = serviceWith(true);
        order.setCurrency("INR");
        order.setTotalAmount(new BigDecimal("23000.00"));
        request.setAppOrderId(orderId);
        request.setCurrency("KWD");
        CurrencyExchangeService fx = dependency(CurrencyExchangeService.class);
        when(fx.convert(new BigDecimal("23000.00"), "INR", "AED")).thenReturn(new BigDecimal("1000.00"));

        service.initiatePayment(request);

        assertEquals(100000L, chargedCents());
        verify(fx, never()).convert(any(), eq("KWD"), any());
        verify(fx, never()).convert(any(), any(), eq("KWD"));
    }

    @Test
    void theHonestCaseIsUntouched() throws Exception {
        PaymentService service = serviceWith(true);
        request.setAppOrderId(orderId);
        request.setAmount(new BigDecimal("1000.00"));

        service.initiatePayment(request);

        assertEquals(100000L, chargedCents());
    }

    // ── The address has to be the payer's own ────────────────────────────────

    private void addressBelongsToSomeoneElse() {
        Users stranger = new Users();
        stranger.setId(UUID.randomUUID());
        address.setUser(stranger);
        request.setAddressId(addressId);
    }

    @Test
    void anOrderPaymentCannotNameSomeoneElsesAddress() throws Exception {
        PaymentService service = serviceWith(true);
        request.setAppOrderId(orderId);
        addressBelongsToSomeoneElse();

        assertThrows(AccessDeniedException.class, () -> service.initiatePayment(request));

        assertNoCharge();
    }

    @Test
    void aCartFirstPaymentCannotEither() throws Exception {
        PaymentService service = serviceWith(true);
        addressBelongsToSomeoneElse();

        assertThrows(AccessDeniedException.class, () -> service.initiatePayment(request));

        assertNoCharge();
    }

    @Test
    void theShoppersOwnAddressIsFine() throws Exception {
        PaymentService service = serviceWith(true);
        request.setAppOrderId(orderId);
        request.setAddressId(addressId);

        service.initiatePayment(request);

        assertEquals(100000L, chargedCents());
    }

    @Test
    void staffPayingForACustomerMayUseTheCustomersAddress() throws Exception {
        // initiatePayment already lets an admin pay a customer's order.
        signedInAs("ROLE_ADMIN");
        PaymentService service = serviceWith(true);
        request.setAppOrderId(orderId);
        order.setUserId(UUID.randomUUID());
        addressBelongsToSomeoneElse();

        service.initiatePayment(request);

        assertEquals(100000L, chargedCents());
    }
}
