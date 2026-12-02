package com.buyology.ecommerce.quiqup.service;

import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.order.service.OrderService;
import com.buyology.ecommerce.quiqup.config.QuiqupProperties;
import com.buyology.ecommerce.quiqup.dto.QuiqupApiResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * What a verified delivery may do to an order, and which order that is.
 *
 * <p>The partner reference used to go straight into a SQL LIKE, so {@code BUY-a1%%%%%%} moved an
 * order nobody knew the id of whenever exactly one matched, and {@code BUY-%%%%%%%%} loaded the whole
 * orders table on every request. And a cancel refunds, so it must be true at Quiqup, not just signed.
 */
class QuiqupDeliveryStatusTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID ORDER_ID = UUID.fromString("0a0b0c0d-1111-4222-8333-444455556666");
    private static final String REFERENCE = "BUY-0A0B0C0D";
    private static final String JOB = "26012997";

    private final QuiqupProperties props = new QuiqupProperties();
    private final OrderRepository orders = mock(OrderRepository.class);
    private final OrderService orderService = mock(OrderService.class);
    private final QuiqupClient client = mock(QuiqupClient.class);
    private final QuiqupDeliveryStatusService service =
            new QuiqupDeliveryStatusService(props, orders, orderService, client);
    private final Order order = new Order();

    @BeforeEach
    void setUp() {
        props.getDispatch().setEnabled(true);
        order.setId(ORDER_ID);
        order.setStatus(OrderStatus.IN_COURIER);
        order.setQuiqupOrderId(JOB);
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order));
        when(orders.findByQuiqupOrderId(JOB)).thenReturn(Optional.of(order));
        when(orders.findByIdBetween(any(), any())).thenReturn(List.of(order));
    }

    private static JsonNode event(String status, String reference) {
        return JSON.createObjectNode().put("status", status).put("partner_order_id", reference);
    }

    private static JsonNode jobEvent(String status) {
        return JSON.createObjectNode().put("status", status).put("order_id", JOB);
    }

    private void jobReads(String state) throws Exception {
        when(client.request(eq("GET"), eq("/orders/" + JOB), isNull()))
                .thenReturn(new QuiqupApiResult(200, true, JSON.readTree("{\"order\":{\"state\":\"" + state + "\"}}")));
    }

    private void assertNotMoved() {
        verify(orderService, never()).syncStatusFromDeliveryPartner(any(), any(), any());
    }

    // ── Which order a reference names ────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {
            "BUY-a1%%%%%%", "BUY-%%%%%%%%", "BUY-________", "BUY-0a0b0c0%", "BUY-0a0b0c0_",
            "BUY-0A0B0C0", "BUY-0A0B0C0D9", "BUY-0A0B0C0D-1", "BUY-0A0B0C0G", "buy-0a0b0c0d",
            "XBUY-0A0B0C0D", " BUY-0A0B0C0D", "BUY-0A0B0C0D ", "BUY-0A0B0C0D\n", "BUY-"})
    void onlyAnExactReferenceReachesTheDatabase(String reference) {
        service.apply(event("collected", reference), "collected");

        verify(orders, never()).findByIdBetween(any(), any());
        assertNotMoved();
    }

    @Test
    void anExactReferenceLooksUpItsRangeOfThePrimaryKey() {
        service.apply(event("collected", REFERENCE), "collected");

        verify(orders).findByIdBetween(UUID.fromString("0a0b0c0d-0000-0000-0000-000000000000"),
                UUID.fromString("0a0b0c0d-ffff-ffff-ffff-ffffffffffff"));
        verify(orderService).syncStatusFromDeliveryPartner(eq(ORDER_ID), eq(OrderStatus.IN_COURIER), anyString());
    }

    @Test
    void theReferenceWeSendIsTheFormThatIsAccepted() {
        assertEquals(REFERENCE, QuiqupOrderMapper.partnerOrderId(ORDER_ID));
    }

    @Test
    void aLowerCaseReferenceIsAcceptedToo() {
        service.apply(event("collected", "BUY-0a0b0c0d"), "collected");

        verify(orderService).syncStatusFromDeliveryPartner(eq(ORDER_ID), any(), any());
    }

    @Test
    void anOrderWithNoJobIsNeverMovedByAReference() {
        // An order we never handed to Quiqup: its prefix is all a stranger could know about it.
        order.setQuiqupOrderId(null);

        service.apply(event("delivered", REFERENCE), "delivered");

        assertNotMoved();
        assertNull(order.getQuiqupStatus(), "nor is anything written to it");
    }

    @Test
    void anOrderWithABlankJobIsNeverMovedByAReference() {
        order.setQuiqupOrderId("  ");

        service.apply(event("delivered", REFERENCE), "delivered");

        assertNotMoved();
    }

    @Test
    void anAmbiguousReferenceMovesNothing() {
        when(orders.findByIdBetween(any(), any())).thenReturn(List.of(order, new Order()));

        service.apply(event("delivered", REFERENCE), "delivered");

        assertNotMoved();
    }

    @Test
    void quiqupsOwnIdIsStillAuthoritative() {
        service.apply(jobEvent("delivered"), "delivered");

        verify(orderService).syncStatusFromDeliveryPartner(eq(ORDER_ID), eq(OrderStatus.DELIVERED), anyString());
        verify(orders, never()).findByIdBetween(any(), any());
    }

    // ── A partner cancellation refunds, so it must be true at Quiqup ─────────

    @Test
    void aCancelTheJobConfirmsMovesTheOrder() throws Exception {
        jobReads("cancelled");

        service.apply(jobEvent("cancelled"), "cancelled");

        verify(orderService).syncStatusFromDeliveryPartner(eq(ORDER_ID), eq(OrderStatus.CANCELLED), anyString());
    }

    @Test
    void aCancelTheJobContradictsMovesNothing() throws Exception {
        jobReads("out_for_delivery");

        assertThrows(QuiqupDeliveryStatusService.PartnerCancelUnconfirmed.class,
                () -> service.apply(jobEvent("cancelled"), "cancelled"));

        assertNotMoved();
    }

    @Test
    void aCancelWhileQuiqupCannotAnswerMovesNothingAndCanBeDeliveredAgain() {
        when(client.request(any(), any(), any())).thenReturn(new QuiqupApiResult(502, false, "timed out", false));

        assertThrows(QuiqupDeliveryStatusService.PartnerCancelUnconfirmed.class,
                () -> service.apply(jobEvent("cancelled"), "cancelled"));

        assertNotMoved();
    }

    @Test
    void anUnreadableJobIsNotAConfirmation() throws Exception {
        when(client.request(any(), any(), any())).thenReturn(new QuiqupApiResult(200, true, JSON.readTree("{}")));

        assertThrows(QuiqupDeliveryStatusService.PartnerCancelUnconfirmed.class,
                () -> service.apply(jobEvent("cancelled"), "cancelled"));

        assertNotMoved();
    }

    @Test
    void whatQuiqupSaidIsRecordedEvenWhenTheCancelWaits() {
        when(client.request(any(), any(), any())).thenReturn(new QuiqupApiResult(502, false, "timed out", false));

        assertThrows(QuiqupDeliveryStatusService.PartnerCancelUnconfirmed.class,
                () -> service.apply(jobEvent("cancelled"), "cancelled"));

        assertEquals("cancelled", order.getQuiqupStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED", "DELIVERED", "FAILED"})
    void aCancelForAFinishedOrderCostsNoCallAndFailsNothing(String status) {
        order.setStatus(OrderStatus.valueOf(status));

        assertDoesNotThrow(() -> service.apply(jobEvent("cancelled"), "cancelled"));

        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(strings = {"collected", "in_transit", "delivered", "delivery_failed"})
    void onlyACancelNeedsTheExtraCall(String status) {
        service.apply(jobEvent(status), status);

        verifyNoInteractions(client);
        verify(orderService).syncStatusFromDeliveryPartner(eq(ORDER_ID), any(), any());
    }

    @Test
    void dispatchOffStaysInert() {
        props.getDispatch().setEnabled(false);

        service.apply(jobEvent("cancelled"), "cancelled");

        verifyNoInteractions(orders, orderService, client);
    }
}
