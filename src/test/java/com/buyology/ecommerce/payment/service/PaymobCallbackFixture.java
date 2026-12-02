package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.event.PaymentFailedEvent;
import com.buyology.ecommerce.order.event.PaymentSucceededEvent;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.payment.config.PaymobProperties;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.domain.PaymentWebhookEvent;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.enums.PaymentPurpose;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.buyology.ecommerce.payment.repository.PaymentWebhookEventRepository;
import com.buyology.ecommerce.payment.repository.ProcessedWebhookEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.persistence.EntityManager;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A {@link PaymentService} on mocks, one unsettled order payment, and correctly signed callbacks.
 *
 * <p>Callback fields are the ones the repo reads and Paymob's sample carries, so a test states only
 * what differs from a plain paid card transaction.
 */
final class PaymobCallbackFixture {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String HMAC_SECRET = "test-hmac-secret";
    static final UUID ORDER = UUID.fromString("0a0b0c0d-0000-4000-8000-000000000001");
    static final long PAYMOB_ORDER = 412345678L;
    static final long PAYMOB_TXN = 36914143L;
    static final long CENTS = 189900L;

    final Object[] mocks;
    final PaymentService service;
    final EntityManager entityManager = mock(EntityManager.class);
    final OrderRepository orders = mock(OrderRepository.class);
    final PaymentProvider provider = new PaymentProvider();
    final PaymentTransaction tx = new PaymentTransaction();
    final List<PaymentTransaction> attempts = new ArrayList<>(List.of(tx));
    final PaymobClient paymob;
    final PaymentTransactionRepository transactions;
    final ProcessedWebhookEventRepository ledger;
    final PaymentWebhookEventRepository events;
    final PaymobProperties properties;
    final ApplicationEventPublisher publisher;
    final PaymentAnomalyService anomalies;

    PaymobCallbackFixture() {
        Constructor<?> ctor = PaymentService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        mocks = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            mocks[i] = types[i] == boolean.class ? Boolean.TRUE
                    : types[i] == ObjectMapper.class ? JSON : mock(types[i]);
        }
        try {
            service = (PaymentService) ctor.newInstance(mocks);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
        paymob = first(PaymobClient.class);
        transactions = first(PaymentTransactionRepository.class);
        ledger = first(ProcessedWebhookEventRepository.class);
        events = first(PaymentWebhookEventRepository.class);
        properties = first(PaymobProperties.class);
        publisher = first(ApplicationEventPublisher.class);
        anomalies = first(PaymentAnomalyService.class);

        provider.setHmacSecret(HMAC_SECRET);
        provider.setSecretKey("secret");
        provider.setApiKey("api-key");
        provider.setBaseUrl("https://uae.paymob.com");
        when(first(PaymentProviderRepository.class).findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));

        tx.setId(UUID.randomUUID());
        tx.setMerchantOrderId(tx.getId().toString());
        tx.setAppOrderId(ORDER);
        tx.setPurpose(PaymentPurpose.ORDER);
        tx.setMethodType(PaymentMethodType.CARD);
        tx.setStatus(PaymentStatus.PENDING);
        tx.setAmountCents(CENTS);
        tx.setCurrency("AED");
        tx.setPaymobOrderId(PAYMOB_ORDER);
        ReflectionTestUtils.setField(tx, "createdAt", Instant.now());

        when(transactions.findByPaymobOrderId(PAYMOB_ORDER)).thenReturn(Optional.of(tx));
        when(transactions.findAllByAppOrderId(ORDER)).thenReturn(attempts);
        when(transactions.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(ledger.claim(any(), any(), any())).thenReturn(1);

        @SuppressWarnings("unchecked")
        ObjectProvider<OrderRepository> orderProvider =
                (ObjectProvider<OrderRepository>) ReflectionTestUtils.getField(service, "orderRepoProvider");
        when(orderProvider.getIfAvailable()).thenReturn(orders);
        when(orderProvider.getObject()).thenReturn(orders);
        Order order = new Order();
        order.setId(ORDER);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        when(orders.findById(ORDER)).thenReturn(Optional.of(order));
    }

    <T> T first(Class<T> type) {
        for (Object m : mocks) {
            if (type.isInstance(m)) return type.cast(m);
        }
        throw new IllegalStateException("no constructor parameter of type " + type);
    }

    /** A plain paid card transaction, shaped like Paymob's sample. Change a copy with {@code put}. */
    static ObjectNode paidTransaction() {
        ObjectNode obj = JSON.createObjectNode();
        obj.put("id", PAYMOB_TXN);
        obj.put("pending", false);
        obj.put("amount_cents", CENTS);
        obj.put("success", true);
        obj.put("is_auth", false);
        obj.put("is_capture", false);
        obj.put("is_standalone_payment", true);
        obj.put("is_voided", false);
        obj.put("is_refunded", false);
        obj.put("is_3d_secure", true);
        obj.put("integration_id", 5133859);
        obj.put("has_parent_transaction", false);
        obj.putObject("order").put("id", PAYMOB_ORDER);
        obj.put("created_at", "2026-11-03T10:47:27.721414");
        obj.put("currency", "AED");
        obj.putObject("source_data").put("type", "card").put("sub_type", "MasterCard").put("pan", "2346");
        obj.put("error_occured", false);
        obj.put("owner", 1854248);
        return obj;
    }

    /** Wraps a transaction the way the Intention API does, with a signature that verifies. */
    Delivery signed(JsonNode obj) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(HMAC_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            String hmac = HexFormat.of().formatHex(
                    mac.doFinal(PaymobHmacValidator.buildConcatString(obj).getBytes(StandardCharsets.UTF_8)));
            ObjectNode root = JSON.createObjectNode().put("type", "TRANSACTION");
            root.set("obj", obj);
            return new Delivery(root.toString(), hmac);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    record Delivery(String payload, String hmac) { }

    boolean deliver(JsonNode obj) {
        Delivery delivery = signed(obj);
        return service.handleWebhook(delivery.payload(), delivery.hmac());
    }

    void paymobAnswers(JsonNode reply) {
        when(paymob.getTransaction(any(), any(), any(), any())).thenReturn(reply);
    }

    long published(Class<?> event) {
        return mockingDetails(publisher).getInvocations().stream()
                .filter(i -> i.getArguments().length == 1 && event.isInstance(i.getArguments()[0]))
                .count();
    }

    long paidEvents() {
        return published(PaymentSucceededEvent.class);
    }

    long failedEvents() {
        return published(PaymentFailedEvent.class);
    }

    /** The audit rows written so far, oldest first. */
    List<PaymentWebhookEvent> storedEvents() {
        ArgumentCaptor<PaymentWebhookEvent> saved = ArgumentCaptor.forClass(PaymentWebhookEvent.class);
        verify(events, atLeast(0)).save(saved.capture());
        return saved.getAllValues();
    }
}
