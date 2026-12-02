package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.AdminRmaView;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.NoteInput;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.RejectInput;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.SettleInput;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Dithari's returns desk: approve, reject, receive and settle distributor returns. */
@RestController
@RequestMapping("/api/admin/distributor-returns")
public class AdminDistributorReturnController {

    private final DistributorReturnService returns;

    public AdminDistributorReturnController(DistributorReturnService returns) {
        this.returns = returns;
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminRmaView>>> list(@RequestParam(required = false) UUID companyId,
                                                                @RequestParam(required = false) String status) {
        return ApiResponse.success(returns.adminList(companyId, status), "Returns");
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminRmaView>> get(@PathVariable String id) {
        return ApiResponse.success(returns.adminGet(id), "Return");
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping("/{id}/photos/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> photo(@PathVariable String id, @PathVariable UUID fileId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "Photo link", returns.adminPhotoUrl(id, fileId)));
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<AdminRmaView>> approve(@PathVariable String id,
                                                             @RequestBody(required = false) NoteInput input) {
        return ApiResponse.success(returns.approve(id, input, SecurityUtils.currentUserId()), "Return approved");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<AdminRmaView>> reject(@PathVariable String id, @RequestBody RejectInput input) {
        return ApiResponse.success(returns.reject(id, input, SecurityUtils.currentUserId()), "Return rejected");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/receive")
    public ResponseEntity<ApiResponse<AdminRmaView>> receive(@PathVariable String id,
                                                             @RequestBody(required = false) NoteInput input) {
        return ApiResponse.success(returns.receive(id, input, SecurityUtils.currentUserId()), "Return received");
    }

    /** Money: a credit note. Its own permission, like every other distributor payment action. */
    @PreAuthorize(AdminGuards.MANAGE_PAYMENTS)
    @PostMapping("/{id}/settle")
    public ResponseEntity<ApiResponse<AdminRmaView>> settle(@PathVariable String id, @RequestBody SettleInput input) {
        return ApiResponse.success(returns.settle(id, input, SecurityUtils.currentUserId()), "Return settled");
    }
}
