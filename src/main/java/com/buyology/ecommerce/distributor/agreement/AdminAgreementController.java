package com.buyology.ecommerce.distributor.agreement;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AdminAgreementView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AgreementInput;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AmendmentInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/** Dithari records distributors' agreements, their signed PDFs and amendments. */
@RestController
@RequestMapping("/api/admin/distributor-agreements")
public class AdminAgreementController {

    private final AgreementService agreements;

    public AdminAgreementController(AgreementService agreements) {
        this.agreements = agreements;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminAgreementView>>> list(@RequestParam(required = false) UUID companyId) {
        return ApiResponse.success(agreements.adminList(companyId), "Agreements");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/{companyId}")
    public ResponseEntity<ApiResponse<AdminAgreementView>> get(@PathVariable UUID companyId) {
        return ApiResponse.success(agreements.adminGet(companyId), "Agreement");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PutMapping("/{companyId}")
    public ResponseEntity<ApiResponse<AdminAgreementView>> save(@PathVariable UUID companyId, @RequestBody AgreementInput input) {
        return ApiResponse.success(agreements.save(companyId, input), "Agreement saved");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping(value = "/{companyId}/signed-file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<AdminAgreementView>> signedFile(@PathVariable UUID companyId,
                                                                      @RequestPart("file") MultipartFile file) {
        return ApiResponse.success(agreements.uploadSignedFile(companyId, file), "Signed agreement uploaded");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping("/{companyId}/amendments")
    public ResponseEntity<ApiResponse<AdminAgreementView>> addAmendment(@PathVariable UUID companyId,
                                                                        @RequestBody AmendmentInput input) {
        return ApiResponse.created(agreements.addAmendment(companyId, input), "Amendment added");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PutMapping("/{companyId}/amendments/{amendmentId}")
    public ResponseEntity<ApiResponse<AdminAgreementView>> updateAmendment(@PathVariable UUID companyId,
                                                                           @PathVariable String amendmentId,
                                                                           @RequestBody AmendmentInput input) {
        return ApiResponse.success(agreements.updateAmendment(companyId, amendmentId, input), "Amendment saved");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @DeleteMapping("/{companyId}/amendments/{amendmentId}")
    public ResponseEntity<ApiResponse<AdminAgreementView>> deleteAmendment(@PathVariable UUID companyId,
                                                                           @PathVariable String amendmentId) {
        return ApiResponse.success(agreements.deleteAmendment(companyId, amendmentId), "Amendment removed");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE)
    @PostMapping(value = "/{companyId}/amendments/{amendmentId}/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<AdminAgreementView>> amendmentFile(@PathVariable UUID companyId,
                                                                         @PathVariable String amendmentId,
                                                                         @RequestPart("file") MultipartFile file) {
        return ApiResponse.success(agreements.uploadAmendmentFile(companyId, amendmentId, file), "Amendment file uploaded");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW)
    @GetMapping("/{companyId}/files/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> fileUrl(@PathVariable UUID companyId, @PathVariable UUID fileId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", agreements.fileUrl(companyId, fileId)));
    }
}
