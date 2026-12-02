package com.buyology.ecommerce.distributor.mdf;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.DetailView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.OverviewView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.RequestInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.RequestView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import org.springframework.http.HttpHeaders;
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

import java.util.UUID;

/** Marketing development funds: owner and buyer. */
@RestController
@RequestMapping("/api/distributor/mdf")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorMdfController {

    private final DistributorAccess access;
    private final MdfService mdf;

    public DistributorMdfController(DistributorAccess access, MdfService mdf) {
        this.access = access;
        this.mdf = mdf;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<OverviewView>> overview() {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        return ApiResponse.success(mdf.overview(me.companyId()), "Marketing funds");
    }

    @GetMapping("/requests/{id}")
    public ResponseEntity<ApiResponse<DetailView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        return ApiResponse.success(mdf.get(me.companyId(), id), "Marketing fund request");
    }

    @PostMapping("/requests")
    public ResponseEntity<ApiResponse<RequestView>> create(@RequestBody RequestInput input) {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        return ApiResponse.created(mdf.save(me, null, input), "Request saved");
    }

    @PutMapping("/requests/{id}")
    public ResponseEntity<ApiResponse<RequestView>> update(@PathVariable String id, @RequestBody RequestInput input) {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        return ApiResponse.success(mdf.save(me, id, input), "Request saved");
    }

    @DeleteMapping("/requests/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        mdf.deleteDraft(me, id);
        return ApiResponse.success(null, "Draft deleted");
    }

    @PostMapping("/requests/{id}/claim")
    public ResponseEntity<ApiResponse<RequestView>> claim(@PathVariable String id, @RequestBody ClaimInput input) {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        return ApiResponse.success(mdf.claim(me, id, input), "Claim submitted");
    }

    @GetMapping("/requests/{id}/proofs/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> proofUrl(@PathVariable String id, @PathVariable UUID fileId) {
        DistributorPrincipal me = access.require(DistributorAction.MDF_MANAGE);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", mdf.proofUrl(me.companyId(), id, fileId)));
    }
}
