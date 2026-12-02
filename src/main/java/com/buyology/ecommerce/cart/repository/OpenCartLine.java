package com.buyology.ecommerce.cart.repository;

import java.math.BigDecimal;
import java.util.UUID;

/** One selected line of a shopper's open cart, as a promo code needs to see it. */
public record OpenCartLine(UUID cartId, String currency, UUID productId, BigDecimal lineTotal) {
}
