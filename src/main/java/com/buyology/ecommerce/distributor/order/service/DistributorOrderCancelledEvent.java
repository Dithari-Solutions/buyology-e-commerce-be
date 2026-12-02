package com.buyology.ecommerce.distributor.order.service;

import java.util.UUID;

/** Published when a distributor order is cancelled, so unfinished card payments for it can be cancelled too. */
public record DistributorOrderCancelledEvent(UUID orderId, UUID companyId) {}
