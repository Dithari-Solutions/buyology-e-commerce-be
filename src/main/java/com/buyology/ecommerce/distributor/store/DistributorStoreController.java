package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.store.DistributorStoreService.ListingUpdate;
import com.buyology.ecommerce.distributor.store.DistributorStoreService.StoreListing;
import com.buyology.ecommerce.distributor.store.DistributorStoreService.StoreView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** "My store": the region store's listings stocked by this distributor. */
@RestController
@RequestMapping("/api/distributor/store")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorStoreController {

    private final DistributorAccess access;
    private final DistributorStoreService store;

    public DistributorStoreController(DistributorAccess access, DistributorStoreService store) {
        this.access = access;
        this.store = store;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<StoreView>> store() {
        DistributorPrincipal me = access.require(DistributorAction.STORE_VIEW);
        return ApiResponse.success(store.store(me.companyId()), "Store");
    }

    @GetMapping("/products")
    public ResponseEntity<ApiResponse<List<StoreListing>>> products() {
        DistributorPrincipal me = access.require(DistributorAction.STORE_VIEW);
        return ApiResponse.success(store.listings(me.companyId()), "Store products");
    }

    @PatchMapping("/products/{id}")
    public ResponseEntity<ApiResponse<StoreListing>> update(@PathVariable UUID id, @RequestBody ListingUpdate update) {
        DistributorPrincipal me = access.require(DistributorAction.STORE_MANAGE);
        return ApiResponse.success(store.update(me.companyId(), id, update), "Store product saved");
    }
}
