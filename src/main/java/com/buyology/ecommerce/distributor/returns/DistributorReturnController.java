package com.buyology.ecommerce.distributor.returns;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.NewReturnInput;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.RmaView;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/** Returns (RMA) on delivered order lines, with proof photos. */
@RestController
@RequestMapping("/api/distributor/returns")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorReturnController {

    private final DistributorAccess access;
    private final DistributorReturnService returns;

    public DistributorReturnController(DistributorAccess access, DistributorReturnService returns) {
        this.access = access;
        this.returns = returns;
    }

    @PostMapping(value = "/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<StoredFileView>> photo(@RequestPart("file") MultipartFile file) {
        DistributorPrincipal me = access.require(DistributorAction.RETURNS_MANAGE);
        return ApiResponse.created(returns.uploadPhoto(me, file), "Photo uploaded");
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<RmaView>>> list(@RequestParam(required = false) String status) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ApiResponse.success(returns.list(me.companyId(), status), "Returns");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<RmaView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ApiResponse.success(returns.get(me.companyId(), id), "Return");
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RmaView>> create(@RequestBody NewReturnInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RETURNS_MANAGE);
        return ApiResponse.created(returns.create(me, input), "Return requested");
    }

    @GetMapping("/{id}/photos/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> photoUrl(@PathVariable String id, @PathVariable UUID fileId) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "Photo link", returns.photoUrl(me.companyId(), id, fileId)));
    }
}
