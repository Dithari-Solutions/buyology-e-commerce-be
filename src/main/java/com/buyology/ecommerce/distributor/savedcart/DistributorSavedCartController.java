package com.buyology.ecommerce.distributor.savedcart;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.savedcart.DistributorSavedCartService.LoadView;
import com.buyology.ecommerce.distributor.savedcart.DistributorSavedCartService.SaveInput;
import com.buyology.ecommerce.distributor.savedcart.DistributorSavedCartService.SavedCartView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** The signed-in member's saved carts. */
@RestController
@RequestMapping("/api/distributor/saved-carts")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorSavedCartController {

    private final DistributorAccess access;
    private final DistributorSavedCartService carts;

    public DistributorSavedCartController(DistributorAccess access, DistributorSavedCartService carts) {
        this.access = access;
        this.carts = carts;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<SavedCartView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.SAVED_CARTS_MANAGE);
        return ApiResponse.success(carts.list(me), "Saved carts");
    }

    @PostMapping
    public ResponseEntity<ApiResponse<SavedCartView>> create(@RequestBody SaveInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SAVED_CARTS_MANAGE);
        return ApiResponse.created(carts.create(me, input), "Cart saved");
    }

    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<SavedCartView>> update(@PathVariable UUID id, @RequestBody SaveInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SAVED_CARTS_MANAGE);
        return ApiResponse.success(carts.update(me, id, input), "Saved cart updated");
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.SAVED_CARTS_MANAGE);
        carts.delete(me, id);
        return ApiResponse.success(null, "Saved cart deleted");
    }

    @PostMapping("/{id}/load")
    public ResponseEntity<ApiResponse<LoadView>> load(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.SAVED_CARTS_MANAGE);
        return ApiResponse.success(carts.load(me, id), "Saved cart");
    }
}
