package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Catalog mirror reads for the network area (case-insensitive SKU match), apart from checkpoint 1's repository. */
public interface ProgrammeCatalogQueries extends Repository<DistributorCatalogItem, UUID> {

    @Query("SELECT i FROM DistributorCatalogItem i WHERE LOWER(i.itemCode) IN :codes")
    List<DistributorCatalogItem> findByLowerCodes(@Param("codes") Collection<String> lowerCaseCodes);
}
