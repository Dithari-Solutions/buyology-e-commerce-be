package com.buyology.ecommerce.membership.service;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.membership.domain.B2bMembership;
import com.buyology.ecommerce.membership.domain.B2bMembership.MembershipStatus;
import com.buyology.ecommerce.membership.repository.B2bMembershipRepository;
import com.buyology.ecommerce.membership.repository.CreditUsageRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Whose freeze a member may lift.
 *
 * <p>A freeze is the only stop control on a membership: overdue credit alone does not block spending.
 * The member's own freeze is a convenience they can undo, but one placed by staff for non-payment or
 * fraud has to stay until staff lift it, or the member simply reinstates the unspent balance.
 */
class B2bMembershipFreezeTest {

    private final B2bMembershipRepository memberships = mock(B2bMembershipRepository.class);
    private final B2bMembershipLifecycleService service =
            new B2bMembershipLifecycleService(memberships, mock(CreditUsageRepository.class));
    private final UUID memberId = UUID.randomUUID();
    private final UUID membershipId = UUID.randomUUID();
    private final B2bMembership membership = new B2bMembership();

    @BeforeEach
    void signInTheMember() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(memberId, null, List.of()));
        ReflectionTestUtils.setField(membership, "id", membershipId);
        membership.setUserId(memberId);
        membership.setStatus(MembershipStatus.ACTIVE);
        when(memberships.findByUserId(memberId)).thenReturn(Optional.of(membership));
        when(memberships.findById(membershipId)).thenReturn(Optional.of(membership));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private void frozenBy(String author) {
        membership.setStatus(MembershipStatus.SUSPENDED);
        membership.setFrozenBy(author);
    }

    private static int status(ResponseEntity<ApiResponse<String>> response) {
        return response.getStatusCode().value();
    }

    @Test
    void aMemberCannotLiftAFreezePlacedByStaff() {
        frozenBy("admin:" + UUID.randomUUID());

        assertEquals(403, status(service.selfUnfreeze()));
        assertEquals(MembershipStatus.SUSPENDED, membership.getStatus());
        verify(memberships, never()).save(any());
    }

    @Test
    void aFreezeWithNoRecordedAuthorIsNotTheMembersToLift() {
        frozenBy(null);

        assertEquals(403, status(service.selfUnfreeze()));
        assertEquals(MembershipStatus.SUSPENDED, membership.getStatus());
    }

    @Test
    void aMemberCanStillLiftTheirOwnFreeze() {
        assertEquals(200, status(service.selfFreeze()));
        assertEquals("self:" + memberId, membership.getFrozenBy());

        assertEquals(200, status(service.selfUnfreeze()));
        assertEquals(MembershipStatus.ACTIVE, membership.getStatus());
        assertNull(membership.getFrozenBy());
    }

    @Test
    void aFreezeFromStaffOutranksOneTheMemberAlreadyPlaced() {
        // Otherwise a member who sees it coming freezes first, staff get "already frozen", and the
        // member lifts it afterwards.
        service.selfFreeze();

        assertEquals(200, status(service.adminFreeze(membershipId, "admin:someone")));

        assertEquals("admin:someone", membership.getFrozenBy());
        assertEquals(403, status(service.selfUnfreeze()));
        assertEquals(MembershipStatus.SUSPENDED, membership.getStatus());
    }

    @Test
    void staffCanStillLiftAnyFreeze() {
        frozenBy("admin:someone");

        assertEquals(200, status(service.adminUnfreeze(membershipId, "admin:someone-else")));
        assertEquals(MembershipStatus.ACTIVE, membership.getStatus());
    }

    @Test
    void unfreezingSomethingThatIsNotFrozenKeepsItsOldAnswer() {
        assertEquals(409, status(service.selfUnfreeze()));
    }
}
