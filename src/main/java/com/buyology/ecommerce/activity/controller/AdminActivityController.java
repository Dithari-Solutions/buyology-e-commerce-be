package com.buyology.ecommerce.activity.controller;

import com.buyology.ecommerce.activity.dto.ActivityEntryResponse;
import com.buyology.ecommerce.activity.service.ActivityQueryService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.response.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * The activity history: who changed which order, product, store, staff account or role, and when.
 * Read by the dashboard's Activity page and the History cards on an order, a product and a store.
 * Super admins, and staff given {@code activity:read}.
 */
@RestController
@RequestMapping("/api/admin/activity")
public class AdminActivityController {

    private final ActivityQueryService queryService;

    public AdminActivityController(ActivityQueryService queryService) {
        this.queryService = queryService;
    }

    @Operation(summary = "List recorded changes, newest first",
            description = "q matches the person's name or email, the item's label and the store's name. "
                    + "from and to are ISO instants; to is exclusive. size is at most 100.")
    @GetMapping
    @PreAuthorize("hasRole('SUPERADMIN') or hasAuthority('activity:read')")
    public ResponseEntity<ApiResponse<PageResponse<ActivityEntryResponse>>> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String entityId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        var filters = new ActivityQueryService.Filters(q, entityType, entityId, action, actorId, from, to);
        return ApiResponse.success(queryService.list(filters, page, size), "Activity fetched");
    }
}
