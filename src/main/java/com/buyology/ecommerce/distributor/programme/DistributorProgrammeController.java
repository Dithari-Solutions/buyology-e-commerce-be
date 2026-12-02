package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.programme.ProgrammeSummaryService.NetworkSummary;
import com.buyology.ecommerce.distributor.programme.ProgrammeSummaryService.ProgrammeSummary;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The programme's overview cards, its settings, and the upload of files that programme records attach. */
@RestController
@RequestMapping("/api/distributor")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorProgrammeController {

    private final DistributorAccess access;
    private final ProgrammeSummaryService summaries;
    private final ProgrammeFileService files;
    private final ProgrammeProperties props;
    private final DistributorProperties distributorProps;

    public DistributorProgrammeController(DistributorAccess access, ProgrammeSummaryService summaries, ProgrammeFileService files,
                                          ProgrammeProperties props, DistributorProperties distributorProps) {
        this.access = access;
        this.summaries = summaries;
        this.files = files;
        this.props = props;
        this.distributorProps = distributorProps;
    }

    @GetMapping("/programme/summary")
    public ResponseEntity<ApiResponse<ProgrammeSummary>> programme() {
        DistributorPrincipal me = access.current();
        return ApiResponse.success(summaries.programme(me), "Programme summary");
    }

    @GetMapping("/network/summary")
    public ResponseEntity<ApiResponse<NetworkSummary>> network() {
        DistributorPrincipal me = access.current();
        return ApiResponse.success(summaries.network(me), "Network summary");
    }

    @GetMapping("/programme/config")
    public ResponseEntity<ApiResponse<ProgrammeConfigView>> config() {
        access.current();
        return ApiResponse.success(ProgrammeConfigView.of(props, distributorProps.getCurrency()), "Programme settings");
    }

    /** One file for an MDF claim, a compliance document or a support message; who may upload depends on what for. */
    @PostMapping(value = "/programme/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<StoredFileView>> upload(@RequestPart("file") MultipartFile file,
                                                              @RequestParam("purpose") String purpose) {
        ProgrammeFile.Purpose wanted = ProgrammeFile.Purpose.fromApi(purpose);
        DistributorAction action = wanted == null ? null : switch (wanted) {
            case MDF_PROOF -> DistributorAction.MDF_MANAGE;
            case COMPLIANCE_DOCUMENT -> DistributorAction.DOCUMENTS_MANAGE;
            case SUPPORT_ATTACHMENT -> DistributorAction.SUPPORT_USE;
            default -> null;
        };
        if (action == null) {
            throw DistributorException.invalid("purpose", "purpose must be mdf_proof, compliance_document or support_attachment");
        }
        DistributorPrincipal me = access.require(action);
        return ApiResponse.created(ProgrammeFileService.view(files.upload(me.companyId(), me.memberId(), me.userId(), file, wanted)),
                "File uploaded");
    }
}
