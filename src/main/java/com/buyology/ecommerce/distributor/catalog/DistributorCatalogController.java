package com.buyology.ecommerce.distributor.catalog;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.ProductView;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageDetails;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** What a distributor can buy: the ERPNext catalog at distributor prices, and the packages offered to it. */
@RestController
@RequestMapping("/api/distributor/catalog")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorCatalogController {

    private final DistributorAccess access;
    private final DistributorCatalogService catalog;
    private final DistributorPackageService packages;

    public DistributorCatalogController(DistributorAccess access, DistributorCatalogService catalog,
                                        DistributorPackageService packages) {
        this.access = access;
        this.catalog = catalog;
        this.packages = packages;
    }

    @GetMapping("/products")
    public ResponseEntity<ApiResponse<List<ProductView>>> products(
            @RequestParam(required = false) String search, @RequestParam(required = false) String category,
            @RequestParam(required = false) String brand, @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "500") int limit) {
        access.require(DistributorAction.CATALOG_VIEW);
        return ApiResponse.success(catalog.listProducts(search, category, brand, sort, limit), "Catalog");
    }

    @GetMapping("/products/{id}")
    public ResponseEntity<ApiResponse<ProductView>> product(@PathVariable UUID id) {
        access.require(DistributorAction.CATALOG_VIEW);
        return ApiResponse.success(catalog.getProduct(id), "Product");
    }

    @GetMapping("/packages")
    public ResponseEntity<ApiResponse<List<PackageDetails>>> packages(@RequestParam(required = false) Boolean featured) {
        DistributorPrincipal me = access.require(DistributorAction.CATALOG_VIEW);
        return ApiResponse.success(packages.listForCompany(me.companyId(), featured), "Packages");
    }

    @GetMapping("/packages/{id}")
    public ResponseEntity<ApiResponse<PackageDetails>> pkg(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.CATALOG_VIEW);
        return ApiResponse.success(packages.getForCompany(me.companyId(), id), "Package");
    }
}
