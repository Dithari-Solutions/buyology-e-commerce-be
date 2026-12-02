package com.buyology.ecommerce.cart.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Runs a cart or checkout request again when it lost a race, so a double-click is not an error.
 *
 * <p>The row lock already makes a double-click's second request wait and then carry on from the
 * first one's result, so this is rarely reached. What remains is everything the lock cannot see: the
 * database giving up on a deadlock, a replica still on the previous image during a deploy writing
 * without the lock, or the {@code @Version} net catching a writer that forgot it. In each of those the
 * transaction is gone and nothing was saved, which makes running it again from the start safe, and
 * the right answer for a shopper who only pressed a button twice.
 *
 * <p>Applied at the controller because it has to sit OUTSIDE the transaction: a transaction that lost
 * is finished, and only a call back through the service's proxy can open a new one. Inside the
 * service this would retry on a dead transaction and change nothing.
 */
@Component
public class CartConflictRetry {

    private static final Logger log = LoggerFactory.getLogger(CartConflictRetry.class);

    static final int MAX_ATTEMPTS = 3;

    private static final long BASE_PAUSE_MS = 30;

    /** What the shopper reads if the race is still being lost after every attempt. */
    static final String CUSTOMER_MESSAGE =
            "Your basket was being updated at the same moment. Nothing was lost: please try again.";

    public <T> T run(Supplier<T> attempt) {
        for (int tries = 1; ; tries++) {
            try {
                return attempt.get();
            } catch (ConcurrencyFailureException e) {
                if (tries >= MAX_ATTEMPTS) {
                    log.warn("[CART] Still conflicting after {} attempts: {}", tries, e.getMessage());
                    throw new IllegalStateException(CUSTOMER_MESSAGE, e);
                }
                log.info("[CART] Attempt {} lost a race and will be repeated: {}", tries, e.getMessage());
                pauseBefore(tries);
            }
        }
    }

    /** Jittered, so two requests that collided once do not collide again in lockstep. */
    private static void pauseBefore(int nextAttempt) {
        try {
            Thread.sleep(BASE_PAUSE_MS * nextAttempt + ThreadLocalRandom.current().nextLong(BASE_PAUSE_MS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(CUSTOMER_MESSAGE, e);
        }
    }
}
