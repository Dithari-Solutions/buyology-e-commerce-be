package com.buyology.ecommerce.distributor.compliance;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.AdminDocumentView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.ReviewInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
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

/** Dithari's review of distributors' compliance documents. */
@RestController
@RequestMapping("/api/admin/distributor-documents")
public class AdminComplianceController {

    private final ComplianceService compliance;

    public AdminComplianceController(ComplianceService compliance) {
        this.compliance = compliance;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminDocumentView>>> list(@RequestParam(required = false) UUID companyId,
                                                                     @RequestParam(required = false) String state) {
        return ApiResponse.success(compliance.adminList(companyId, state), "Compliance documents");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/{companyId}")
    public ResponseEntity<ApiResponse<List<AdminDocumentView>>> company(@PathVariable UUID companyId) {
        return ApiResponse.success(compliance.adminList(companyId, null), "Compliance documents");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping("/{companyId}/{kind}/review")
    public ResponseEntity<ApiResponse<AdminDocumentView>> review(@PathVariable UUID companyId, @PathVariable String kind,
                                                                 @RequestBody ReviewInput input) {
        return ApiResponse.success(compliance.review(companyId, kind, input), "Document reviewed");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/{companyId}/{kind}/files/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> fileUrl(@PathVariable UUID companyId, @PathVariable String kind,
                                                              @PathVariable UUID fileId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", compliance.adminFileUrl(companyId, kind, fileId)));
    }
}
