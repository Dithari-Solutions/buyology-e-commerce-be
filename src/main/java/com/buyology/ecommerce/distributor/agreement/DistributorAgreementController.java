package com.buyology.ecommerce.distributor.agreement;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.ChangeRequestInput;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.FullView;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.support.SupportDtos.TicketView;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The distributor's agreement with Dithari: owner and finance. Change requests also need support.use. */
@RestController
@RequestMapping("/api/distributor/agreement")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorAgreementController {

    private final DistributorAccess access;
    private final AgreementService agreements;

    public DistributorAgreementController(DistributorAccess access, AgreementService agreements) {
        this.access = access;
        this.agreements = agreements;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<FullView>> get() {
        DistributorPrincipal me = access.require(DistributorAction.AGREEMENT_VIEW);
        return ApiResponse.success(agreements.view(me.companyId()), "Agreement");
    }

    @PostMapping("/requests")
    public ResponseEntity<ApiResponse<TicketView>> request(@RequestBody ChangeRequestInput input) {
        DistributorPrincipal me = access.require(DistributorAction.AGREEMENT_VIEW);
        if (!me.can(DistributorAction.SUPPORT_USE)) throw DistributorException.forbidden();
        return ApiResponse.created(agreements.requestChange(me, input), "Request sent");
    }

    @GetMapping("/files/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> fileUrl(@PathVariable UUID fileId) {
        DistributorPrincipal me = access.require(DistributorAction.AGREEMENT_VIEW);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", agreements.fileUrl(me.companyId(), fileId)));
    }
}
