package com.buyology.ecommerce.cart.repository;

import com.buyology.ecommerce.cart.domain.Cart;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

class CartRowLockImpl implements CartRowLock {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public void lockForEdit(Cart cart) {
        // A cart saved earlier in this transaction has no row to refresh until it is flushed, and a
        // pending change must reach the row rather than be overwritten by the re-read.
        entityManager.flush();
        entityManager.refresh(cart, LockModeType.PESSIMISTIC_WRITE);
    }
}
