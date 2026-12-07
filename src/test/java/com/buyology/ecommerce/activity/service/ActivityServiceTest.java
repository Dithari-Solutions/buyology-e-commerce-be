package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.activity.domain.ActivityEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ActivityServiceTest {

    private final ActivityEventWriter writer = mock(ActivityEventWriter.class);
    private final ActivityService service = new ActivityService(writer);

    @AfterEach
    void tidy() {
        SecurityContextHolder.clearContext();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void outsideATransactionItIsWrittenStraightAwayWithTheSignedInStaffMember() {
        UUID staff = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(staff, null, List.of()));
        UUID order = UUID.randomUUID();

        service.record(ActivityActions.ORDER_STATUS_CHANGE, ActivityActions.ORDER, order, "1a2b3c4d", null,
                ActivityChanges.of().change("status", "PAID", "PACKAGING"), "  Packed  ");

        ArgumentCaptor<ActivityEvent> saved = ArgumentCaptor.forClass(ActivityEvent.class);
        verify(writer).write(saved.capture());
        ActivityEvent e = saved.getValue();
        assertThat(e.getActorId()).isEqualTo(staff);
        assertThat(e.getEntityId()).isEqualTo(order.toString());
        assertThat(e.getAction()).isEqualTo("ORDER_STATUS_CHANGE");
        assertThat(e.getChanges()).isEqualTo("[{\"field\":\"status\",\"from\":\"PAID\",\"to\":\"PACKAGING\"}]");
        assertThat(e.getNote()).isEqualTo("Packed");
        assertThat(e.getOutcome()).isEqualTo("SUCCESS");
        assertThat(e.getId()).isNotNull();
        assertThat(e.getCreatedAt()).isNotNull();
    }

    @Test
    void insideATransactionItWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        service.record(ActivityActions.PRODUCT_TRASH, ActivityActions.PRODUCT, UUID.randomUUID(), "Phone", null, null);
        verifyNoInteractions(writer);

        List<TransactionSynchronization> pending = TransactionSynchronizationManager.getSynchronizations();
        assertThat(pending).hasSize(1);
        pending.get(0).afterCommit();
        verify(writer).write(any(ActivityEvent.class));
    }

    @Test
    void aRolledBackChangeLeavesNoHistory() {
        TransactionSynchronizationManager.initSynchronization();
        service.record(ActivityActions.PRODUCT_TRASH, ActivityActions.PRODUCT, UUID.randomUUID(), "Phone", null, null);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(writer);
    }

    @Test
    void theServerIsNoActorAndAFailingWriterNeverReachesTheCaller() {
        doThrow(new IllegalStateException("database down")).when(writer).write(any());
        service.record(ActivityActions.PRODUCT_DELETE, ActivityActions.PRODUCT, UUID.randomUUID(), "x".repeat(400), null,
                null, "n".repeat(2000));
        ArgumentCaptor<ActivityEvent> saved = ArgumentCaptor.forClass(ActivityEvent.class);
        verify(writer).write(saved.capture());
        assertThat(saved.getValue().getActorId()).isNull();
        assertThat(saved.getValue().getEntityLabel()).hasSizeLessThanOrEqualTo(ActivityService.MAX_LABEL);
        assertThat(saved.getValue().getNote()).hasSizeLessThanOrEqualTo(ActivityService.MAX_NOTE);
    }
}
