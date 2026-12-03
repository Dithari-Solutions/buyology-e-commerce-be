package com.buyology.ecommerce.revenue.controller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.revenue.dto.ProductSalesReportResponse;
import com.buyology.ecommerce.revenue.service.SalesReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Sales reports for the admin "Sales &amp; Orders" page. Guarded like the revenue reports
 * ({@link AdminRevenueController}): whoever may read revenue may read sales.
 */
@RestController
@RequestMapping("/api/admin/sales")
@Tag(name = "Admin Sales", description = "Units and revenue per product")
public class AdminSalesController {

    private final SalesReportService salesReportService;

    public AdminSalesController(SalesReportService salesReportService) {
        this.salesReportService = salesReportService;
    }

    @Operation(summary = "Units sold, orders and revenue per product over a date range",
            description = "from/to are inclusive UTC dates (at most 366 days). Same sale rules and AED "
                    + "conversion as the platform revenue report; revenue is the gross line total.")
    @PreAuthorize("hasRole('SUPERADMIN') or hasAuthority('revenue:read') or @rbacPolicy.legacyAdmin()")
    @GetMapping("/products")
    public ResponseEntity<ApiResponse<ProductSalesReportResponse>> productSales(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID storeId,
            @RequestParam(defaultValue = "EN") String lang) {
        return ApiResponse.success(salesReportService.productSales(from, to, storeId, lang), "Product sales");
    }
}
