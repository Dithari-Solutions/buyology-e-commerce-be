package com.buyology.ecommerce.notification.service;

import com.buyology.ecommerce.notification.domain.UserPushToken;
import com.buyology.ecommerce.notification.domain.UserPushToken.DeviceType;
import com.buyology.ecommerce.notification.repository.UserPushTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** One phone, one account: what registering and signing out do to a device's push token. */
class PushTokenServiceTest {

    private static final String TOKEN = "ExponentPushToken[abc123]";

    private final UUID user = UUID.randomUUID();
    private final UUID session = UUID.randomUUID();
    private UserPushTokenRepository repository;
    private PushTokenService service;

    @BeforeEach
    void setUp() {
        repository = mock(UserPushTokenRepository.class);
        when(repository.save(any(UserPushToken.class))).thenAnswer(call -> call.getArgument(0));
        service = new PushTokenService(repository);
    }

    // ── Registering ──────────────────────────────────────────────────────────

    @Test
    void registeringTakesTheTokenAwayFromEveryOtherAccountFirst() {
        when(repository.findByUserIdAndDeviceType(user, DeviceType.IOS)).thenReturn(Optional.empty());

        service.register(user, session, TOKEN, DeviceType.IOS);

        InOrder order = inOrder(repository);
        order.verify(repository).deleteHeldByOthers(TOKEN, user, DeviceType.IOS);
        ArgumentCaptor<UserPushToken> saved = ArgumentCaptor.forClass(UserPushToken.class);
        order.verify(repository).save(saved.capture());
        assertEquals(user, saved.getValue().getUserId());
        assertEquals(TOKEN, saved.getValue().getFcmToken());
        assertEquals(DeviceType.IOS, saved.getValue().getDeviceType());
        assertEquals(session, saved.getValue().getSessionId());
    }

    @Test
    void registeringAgainMovesTheRowToTheNewTokenAndSession() {
        UserPushToken existing = new UserPushToken();
        existing.setUserId(user);
        existing.setDeviceType(DeviceType.ANDROID);
        existing.setFcmToken("ExponentPushToken[old]");
        existing.setSessionId(UUID.randomUUID());
        when(repository.findByUserIdAndDeviceType(user, DeviceType.ANDROID)).thenReturn(Optional.of(existing));

        service.register(user, session, TOKEN, DeviceType.ANDROID);

        verify(repository).save(existing);
        assertEquals(TOKEN, existing.getFcmToken());
        assertEquals(session, existing.getSessionId());
    }

    @Test
    void aTokenFromBeforeSessionsWereNamedRegistersUnbound() {
        when(repository.findByUserIdAndDeviceType(user, DeviceType.IOS)).thenReturn(Optional.empty());

        service.register(user, null, TOKEN, DeviceType.IOS);

        ArgumentCaptor<UserPushToken> saved = ArgumentCaptor.forClass(UserPushToken.class);
        verify(repository).save(saved.capture());
        assertNull(saved.getValue().getSessionId());
    }

    @Test
    void unregisteringRemovesThatDeviceTypesRow() {
        UserPushToken existing = new UserPushToken();
        when(repository.findByUserIdAndDeviceType(user, DeviceType.IOS)).thenReturn(Optional.of(existing));

        service.unregister(user, DeviceType.IOS);

        verify(repository).delete(existing);
    }

    // ── Signing out ──────────────────────────────────────────────────────────

    @Test
    void signingOutRemovesWhatThatSessionRegistered() {
        when(repository.deleteByUserIdAndSessionId(user, session)).thenReturn(1);

        assertEquals(1, service.forgetSession(user, session, true, true));

        verify(repository, never()).deleteUnboundByUserId(any());
    }

    @Test
    void aPhoneThatRegisteredBeforeSessionsWereRecordedLosesTheAccountsUnboundTokens() {
        when(repository.deleteByUserIdAndSessionId(user, session)).thenReturn(0);
        when(repository.deleteUnboundByUserId(user)).thenReturn(1);

        assertEquals(1, service.forgetSession(user, session, true, true));
    }

    @Test
    void aSessionWithNoFamilyGoesStraightToTheUnboundTokens() {
        when(repository.deleteUnboundByUserId(user)).thenReturn(2);

        assertEquals(2, service.forgetSession(user, null, true, true));

        verify(repository, never()).deleteByUserIdAndSessionId(any(), any());
    }

    @Test
    void aBrowserSignOutNeverTouchesThePhonesUnboundTokens() {
        service.forgetSession(user, session, false, true);

        verify(repository).deleteByUserIdAndSessionId(user, session);
        verify(repository, never()).deleteUnboundByUserId(any());
    }

    @Test
    void aSessionThatHadAlreadyEndedCannotReachAnotherPhone() {
        // An old copy of a refresh cookie: it may clean up after its own session, nothing more.
        service.forgetSession(user, session, true, false);

        verify(repository).deleteByUserIdAndSessionId(user, session);
        verify(repository, never()).deleteUnboundByUserId(any());
    }

    @Test
    void noUserNoChange() {
        assertEquals(0, service.forgetSession(null, session, true, true));

        verifyNoInteractions(repository);
    }
}
