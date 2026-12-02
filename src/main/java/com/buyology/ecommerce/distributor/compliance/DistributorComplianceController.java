package com.buyology.ecommerce.distributor.compliance;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.DocumentView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.UploadInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Compliance documents: the owner only (they include identity documents). */
@RestController
@RequestMapping("/api/distributor/compliance-documents")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorComplianceController {

    private final DistributorAccess access;
    private final ComplianceService compliance;

    public DistributorComplianceController(DistributorAccess access, ComplianceService compliance) {
        this.access = access;
        this.compliance = compliance;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<DocumentView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.DOCUMENTS_MANAGE);
        return ApiResponse.success(compliance.list(me.companyId()), "Compliance documents");
    }

    @PostMapping("/{kind}")
    public ResponseEntity<ApiResponse<DocumentView>> upload(@PathVariable String kind, @RequestBody UploadInput input) {
        DistributorPrincipal me = access.require(DistributorAction.DOCUMENTS_MANAGE);
        return ApiResponse.success(compliance.upload(me, kind, input), "Document uploaded for review");
    }

    @GetMapping("/{kind}/files/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> fileUrl(@PathVariable String kind, @PathVariable UUID fileId) {
        DistributorPrincipal me = access.require(DistributorAction.DOCUMENTS_MANAGE);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", compliance.fileUrl(me.companyId(), kind, fileId)));
    }
}
