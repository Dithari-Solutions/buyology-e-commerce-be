package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import com.buyology.ecommerce.distributor.packages.PackageDtos.AdminPackageView;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageInput;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageStatusInput;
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

/** Packages Dithari offers distributors. */
@RestController
@RequestMapping("/api/admin/distributor-packages")
public class AdminDistributorPackageController {

    private final DistributorPackageService packages;

    public AdminDistributorPackageController(DistributorPackageService packages) {
        this.packages = packages;
    }

    @PreAuthorize(AdminGuards.VIEW_CATALOG)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminPackageView>>> list(@RequestParam(required = false) String status) {
        return ApiResponse.success(packages.adminList(status), "Packages");
    }

    @PreAuthorize(AdminGuards.VIEW_CATALOG)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminPackageView>> get(@PathVariable UUID id) {
        return ApiResponse.success(packages.adminGet(id), "Package");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PostMapping
    public ResponseEntity<ApiResponse<AdminPackageView>> create(@RequestBody PackageInput input) {
        return ApiResponse.created(packages.create(input, SecurityUtils.currentUserId()), "Package created");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminPackageView>> update(@PathVariable UUID id, @RequestBody PackageInput input) {
        return ApiResponse.success(packages.update(id, input), "Package saved");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PostMapping("/{id}/duplicate")
    public ResponseEntity<ApiResponse<AdminPackageView>> duplicate(@PathVariable UUID id,
            @RequestBody(required = false) com.buyology.ecommerce.distributor.packages.PackageDtos.DuplicateInput input) {
        return ApiResponse.created(packages.duplicate(id, input, SecurityUtils.currentUserId()), "Package duplicated");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PostMapping("/{id}/status")
    public ResponseEntity<ApiResponse<AdminPackageView>> status(@PathVariable UUID id, @RequestBody PackageStatusInput input) {
        return ApiResponse.success(packages.setStatus(id, input == null ? null : input.status()), "Package status saved");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PostMapping(value = "/{id}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<AdminPackageView>> image(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ApiResponse.success(packages.uploadImage(id, file), "Package image saved");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID id) {
        packages.delete(id);
        return ApiResponse.success(null, "Package deleted");
    }
}
