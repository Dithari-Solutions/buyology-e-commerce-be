package com.buyology.ecommerce.cart.repository;

import com.buyology.ecommerce.cart.domain.Cart;

/**
 * The cart's row lock: what makes changes to one basket happen one at a time.
 *
 * <p>{@code carts.total_price} is a sum of the lines, recalculated by reading them and writing the
 * result. At READ COMMITTED two parallel edits to different lines each read the other's line as it
 * was and the last commit wins, leaving a stored total that is simply wrong. A shopper can do that by
 * accident, tapping two steppers quickly, and on purpose, repeating it until the total drops.
 *
 * <p><b>Every path that writes a cart takes this first</b>, before it reads the lines. Serialising the
 * writers is the fix; {@code @Version} on the entity is the net under it, for a writer that one day
 * forgets. It is a real row lock, so it holds across both replicas, and it is per shopper, so nothing
 * waits on it except that shopper's own other requests.
 *
 * <p><b>The lock order, everywhere: credential, then cart, then orders, then promo, then stock.</b>
 * Order creation holds the cart and then writes an order, so anything that holds an order and then
 * touches its cart — the payment listener and the reconciler, which clear the basket after settling —
 * must take the cart FIRST or the two deadlock. That is what {@code OrderService.lockCartOf} is for.
 *
 * <p>A fragment rather than an {@code EntityManager} in each service because the services are built
 * with mocks throughout the suite, and on a mocked repository this is simply a no-op.
 */
public interface CartRowLock {

    /**
     * Takes the row lock on this cart and re-reads it under the lock, waiting if another transaction
     * holds it. The lock lasts until the surrounding transaction ends, so this must run inside one.
     *
     * <p>A refresh, deliberately, and not a locking query. The cart has usually just been found by a
     * plain lookup, and Hibernate answers a locking query for an entity it already holds by comparing
     * versions and failing on a difference. That would turn a shopper's double-click, whose second
     * request has just queued behind the first, into a conflict error. Re-reading takes the first
     * request's result as the starting point instead, which is the whole idea.
     *
     * <p>The caller must look at the cart again afterwards: the status it found it in may be gone.
     */
    void lockForEdit(Cart cart);
}
