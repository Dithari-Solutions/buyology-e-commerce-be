package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.AdminItemUpdate;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.AdminItemView;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.CatalogFacetsView;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.CatalogConfigView;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.SyncRunView;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogSync;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogSyncService;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.erpnext.config.ErpNextProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** The ERPNext catalog mirror: Dithari's controls on each item, and the sync. */
@RestController
@RequestMapping("/api/admin/distributor-catalog")
public class AdminDistributorCatalogController {

    private final DistributorCatalogService catalog;
    private final DistributorCatalogSyncService sync;
    private final DistributorProperties props;
    private final ErpNextProperties erpProps;

    public AdminDistributorCatalogController(DistributorCatalogService catalog, DistributorCatalogSyncService sync,
                                             DistributorProperties props, ErpNextProperties erpProps) {
        this.catalog = catalog;
        this.sync = sync;
        this.props = props;
        this.erpProps = erpProps;
    }

    @PreAuthorize(AdminGuards.VIEW_CATALOG)
    @GetMapping("/items")
    public ResponseEntity<ApiResponse<PageResponse<AdminItemView>>> items(@RequestParam(required = false) String q,
                                                                          @RequestParam(required = false) Boolean hidden,
                                                                          @RequestParam(required = false) String group,
                                                                          @RequestParam(required = false) String brand,
                                                                          @RequestParam(defaultValue = "0") int page,
                                                                          @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.success(catalog.adminList(q, hidden, group, brand, page, size), "Catalog items");
    }

    @PreAuthorize(AdminGuards.VIEW_CATALOG)
    @GetMapping("/facets")
    public ResponseEntity<ApiResponse<CatalogFacetsView>> facets() {
        return ApiResponse.success(catalog.adminFacets(), "Catalog groups and brands");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PatchMapping("/items/{id}")
    public ResponseEntity<ApiResponse<AdminItemView>> update(@PathVariable UUID id, @RequestBody AdminItemUpdate update) {
        return ApiResponse.success(catalog.adminUpdate(id, update), "Catalog item saved");
    }

    @PreAuthorize(AdminGuards.MANAGE_CATALOG)
    @PostMapping("/sync")
    public ResponseEntity<ApiResponse<SyncRunView>> syncNow() {
        DistributorCatalogSync run = sync.startManualSync(SecurityUtils.currentUserId());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new ApiResponse<>(202, "Catalog sync started", SyncRunView.of(run)));
    }

    @PreAuthorize(AdminGuards.VIEW_CATALOG)
    @GetMapping("/sync/runs")
    public ResponseEntity<ApiResponse<List<SyncRunView>>> runs(@RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.success(sync.recentRuns(limit).stream().map(SyncRunView::of).toList(), "Sync runs");
    }

    @PreAuthorize(AdminGuards.VIEW_CATALOG)
    @GetMapping("/config")
    public ResponseEntity<ApiResponse<CatalogConfigView>> config() {
        List<DistributorCatalogSync> last = sync.recentRuns(1);
        return ApiResponse.success(new CatalogConfigView(erpProps.isEnabled(), sync.scheduledSyncEnabled(),
                props.getErp().getCatalogSyncIntervalMs() / 60_000, props.getErp().getPriceList(), props.getErp().getWarehouses(),
                props.getErp().isUseStandardRate(), props.getCurrency(), last.isEmpty() ? null : SyncRunView.of(last.get(0))),
                "Catalog settings");
    }
}
