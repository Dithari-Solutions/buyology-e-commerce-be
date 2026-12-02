package com.buyology.ecommerce.distributor.warehouse;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.warehouse.WarehouseDtos.WarehouseInput;
import com.buyology.ecommerce.distributor.warehouse.WarehouseDtos.WarehouseView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Ship-to warehouses. Every role reads them (checkout needs them); owner and logistics edit them. */
@RestController
@RequestMapping("/api/distributor/warehouses")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorWarehouseController {

    private final DistributorAccess access;
    private final DistributorWarehouseService warehouses;

    public DistributorWarehouseController(DistributorAccess access, DistributorWarehouseService warehouses) {
        this.access = access;
        this.warehouses = warehouses;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<WarehouseView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(warehouses.list(me.companyId()), "Warehouses");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<WarehouseView>> get(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(warehouses.get(me.companyId(), id), "Warehouse");
    }

    @PostMapping
    public ResponseEntity<ApiResponse<WarehouseView>> create(@RequestBody WarehouseInput input) {
        DistributorPrincipal me = access.require(DistributorAction.WAREHOUSES_MANAGE);
        return ApiResponse.created(warehouses.create(me.companyId(), input), "Warehouse added");
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<WarehouseView>> update(@PathVariable UUID id, @RequestBody WarehouseInput input) {
        DistributorPrincipal me = access.require(DistributorAction.WAREHOUSES_MANAGE);
        return ApiResponse.success(warehouses.update(me.companyId(), id, input), "Warehouse saved");
    }

    @PostMapping("/{id}/default")
    public ResponseEntity<ApiResponse<WarehouseView>> makeDefault(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.WAREHOUSES_MANAGE);
        return ApiResponse.success(warehouses.makeDefault(me.companyId(), id), "Default warehouse set");
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.WAREHOUSES_MANAGE);
        warehouses.delete(me.companyId(), id);
        return ApiResponse.success(null, "Warehouse removed");
    }
}
