package com.buyology.ecommerce.cart.service;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins what happens to a request that lost a race. It is repeated, because the transaction is gone and
 * nothing was saved; a shopper who pressed a button twice must not be shown an error for it.
 */
class CartConflictRetryTest {

    private final CartConflictRetry retry = new CartConflictRetry();
    private final AtomicInteger attempts = new AtomicInteger();

    @Test
    void aVersionConflictIsRunAgainAndTheShopperSeesTheResult() {
        String result = retry.run(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new ObjectOptimisticLockingFailureException("Cart", "id");
            }
            return "cart";
        });

        assertEquals("cart", result);
        assertEquals(2, attempts.get());
    }

    @Test
    void losingADeadlockIsRunAgainToo() {
        String result = retry.run(() -> {
            if (attempts.incrementAndGet() < CartConflictRetry.MAX_ATTEMPTS) {
                throw new CannotAcquireLockException("deadlock detected");
            }
            return "cart";
        });

        assertEquals("cart", result);
        assertEquals(CartConflictRetry.MAX_ATTEMPTS, attempts.get());
    }

    @Test
    void itGivesUpWithSomethingAShopperCanReadRatherThanAFiveHundred() {
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> retry.run(() -> {
            attempts.incrementAndGet();
            throw new ObjectOptimisticLockingFailureException("Cart", "id");
        }));

        assertEquals(CartConflictRetry.MAX_ATTEMPTS, attempts.get());
        assertEquals(CartConflictRetry.CUSTOMER_MESSAGE, refused.getMessage());
    }

    @Test
    void anythingThatIsNotARaceIsNeverRepeated() {
        // A refused sale or a broken constraint is an answer, and running it again changes nothing.
        assertThrows(DataIntegrityViolationException.class, () -> retry.run(() -> {
            attempts.incrementAndGet();
            throw new DataIntegrityViolationException("duplicate");
        }));

        assertEquals(1, attempts.get());
    }
}
