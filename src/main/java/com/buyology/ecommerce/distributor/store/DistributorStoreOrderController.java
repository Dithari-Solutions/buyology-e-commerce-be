package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.store.DistributorStoreOrderService.StatusInput;
import com.buyology.ecommerce.distributor.store.DistributorStoreOrderService.StoreOrder;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** "Store orders": the region store's retail orders, fulfilled from the distributor dashboard. */
@RestController
@RequestMapping("/api/distributor/store/orders")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorStoreOrderController {

    private final DistributorAccess access;
    private final DistributorStoreOrderService storeOrders;

    public DistributorStoreOrderController(DistributorAccess access, DistributorStoreOrderService storeOrders) {
        this.access = access;
        this.storeOrders = storeOrders;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<StoreOrder>>> list(@RequestParam(required = false) String status,
                                                                      @RequestParam(required = false) String q,
                                                                      @RequestParam(defaultValue = "0") int page,
                                                                      @RequestParam(defaultValue = "50") int size) {
        DistributorPrincipal me = access.require(DistributorAction.STORE_ORDERS_VIEW);
        return ApiResponse.success(storeOrders.list(me, status, q, page, size), "Store orders");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<StoreOrder>> get(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.STORE_ORDERS_VIEW);
        return ApiResponse.success(storeOrders.get(me, id), "Store order");
    }

    @PostMapping("/{id}/status")
    public ResponseEntity<ApiResponse<StoreOrder>> move(@PathVariable UUID id, @RequestBody StatusInput input) {
        DistributorPrincipal me = access.require(DistributorAction.STORE_ORDERS_FULFIL);
        return ApiResponse.success(storeOrders.move(me, id, input), "Store order updated");
    }
}
