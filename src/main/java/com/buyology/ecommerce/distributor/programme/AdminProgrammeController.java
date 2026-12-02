package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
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

import java.util.UUID;

/** Programme settings for the admin dashboard, and staff uploads (support reply attachments). */
@RestController
@RequestMapping("/api/admin/distributor-programme")
public class AdminProgrammeController {

    private final ProgrammeFileService files;
    private final ProgrammeCompanies companies;
    private final StaffCaller staff;
    private final ProgrammeProperties props;
    private final DistributorProperties distributorProps;

    public AdminProgrammeController(ProgrammeFileService files, ProgrammeCompanies companies, StaffCaller staff,
                                    ProgrammeProperties props, DistributorProperties distributorProps) {
        this.files = files;
        this.companies = companies;
        this.staff = staff;
        this.props = props;
        this.distributorProps = distributorProps;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW + " or hasAuthority('" + ProgrammeAdminGuards.SUPPORT + "')")
    @GetMapping("/config")
    public ResponseEntity<ApiResponse<ProgrammeConfigView>> config() {
        return ApiResponse.success(ProgrammeConfigView.of(props, distributorProps.getCurrency()), "Programme settings");
    }

    /** A file Dithari attaches to a reply on one company's ticket; it can only be attached to that company's tickets. */
    @PreAuthorize(ProgrammeAdminGuards.UPLOAD)
    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<StoredFileView>> upload(@RequestPart("file") MultipartFile file,
                                                              @RequestParam("companyId") UUID companyId,
                                                              @RequestParam("purpose") String purpose) {
        if (ProgrammeFile.Purpose.fromApi(purpose) != ProgrammeFile.Purpose.SUPPORT_ATTACHMENT) {
            throw DistributorException.invalid("purpose", "purpose must be support_attachment");
        }
        companies.get(companyId);
        return ApiResponse.created(ProgrammeFileService.view(files.upload(companyId, null, staff.userId(), file,
                ProgrammeFile.Purpose.SUPPORT_ATTACHMENT)), "File uploaded");
    }
}
