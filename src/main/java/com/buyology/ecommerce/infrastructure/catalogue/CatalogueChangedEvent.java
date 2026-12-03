package com.buyology.ecommerce.infrastructure.catalogue;

/**
 * Published on each replica when it sees the catalogue version change, whoever changed it.
 *
 * <p>For in-process memos that sit underneath the catalogue responses (ProductService's primary
 * category set, for one): clearing them here means the reload a bump triggers reads fresh values.
 * Listeners run on the version poller's thread, so they must be quick and must not throw.
 */
public record CatalogueChangedEvent(long version) {}
