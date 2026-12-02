package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.AdminReportView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CommentInput;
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

/** Dithari's review of distributors' sell-out reports. */
@RestController
@RequestMapping("/api/admin/distributor-sell-out")
public class AdminSellOutController {

    private final SellOutService sellOut;

    public AdminSellOutController(SellOutService sellOut) {
        this.sellOut = sellOut;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/reports")
    public ResponseEntity<ApiResponse<List<AdminReportView>>> list(@RequestParam(required = false) UUID companyId,
                                                                   @RequestParam(required = false) String status,
                                                                   @RequestParam(required = false) String period) {
        return ApiResponse.success(sellOut.adminList(companyId, status, period), "Sell-out reports");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/reports/{companyId}/{period}")
    public ResponseEntity<ApiResponse<AdminReportView>> get(@PathVariable UUID companyId, @PathVariable String period) {
        return ApiResponse.success(sellOut.adminGet(companyId, period), "Sell-out report");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping("/reports/{companyId}/{period}/accept")
    public ResponseEntity<ApiResponse<AdminReportView>> accept(@PathVariable UUID companyId, @PathVariable String period) {
        return ApiResponse.success(sellOut.accept(companyId, period), "Report accepted");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping("/reports/{companyId}/{period}/request-correction")
    public ResponseEntity<ApiResponse<AdminReportView>> correction(@PathVariable UUID companyId, @PathVariable String period,
                                                                   @RequestBody CommentInput input) {
        return ApiResponse.success(sellOut.requestCorrection(companyId, period, input), "Correction requested");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/reports/{companyId}/{period}/upload/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> uploadUrl(@PathVariable UUID companyId, @PathVariable String period) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", sellOut.adminUploadUrl(companyId, period)));
    }
}
