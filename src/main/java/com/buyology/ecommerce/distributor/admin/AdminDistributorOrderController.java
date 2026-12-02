package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.order.OrderDtos.AdminOrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ApprovalView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CancelInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.DeliverInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipInput;
import com.buyology.ecommerce.distributor.order.service.DistributorApprovalService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Distributor orders for Dithari staff: the lifecycle, the ERPNext push and the store push. */
@RestController
@RequestMapping("/api/admin/distributor-orders")
public class AdminDistributorOrderController {

    private final DistributorOrderService orders;
    private final DistributorApprovalService approvals;

    public AdminDistributorOrderController(DistributorOrderService orders, DistributorApprovalService approvals) {
        this.orders = orders;
        this.approvals = approvals;
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<AdminOrderView>>> list(@RequestParam(required = false) String status,
                                                                          @RequestParam(required = false) UUID companyId,
                                                                          @RequestParam(required = false) String q,
                                                                          @RequestParam(defaultValue = "0") int page,
                                                                          @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.success(orders.adminList(status, companyId, q, page, size), "Distributor orders");
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping("/approvals")
    public ResponseEntity<ApiResponse<List<ApprovalView>>> approvals(@RequestParam(required = false) UUID companyId,
                                                                     @RequestParam(required = false) String status) {
        return ApiResponse.success(approvals.adminList(companyId, status), "Approval requests");
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminOrderView>> get(@PathVariable String id) {
        return ApiResponse.success(orders.adminGet(id), "Distributor order");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/processing")
    public ResponseEntity<ApiResponse<AdminOrderView>> processing(@PathVariable String id) {
        return ApiResponse.success(orders.markProcessing(id, SecurityUtils.currentUserId()), "Order is processing");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/ship")
    public ResponseEntity<ApiResponse<AdminOrderView>> ship(@PathVariable String id, @RequestBody ShipInput input) {
        return ApiResponse.success(orders.ship(id, input, SecurityUtils.currentUserId()), "Order shipped");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/deliver")
    public ResponseEntity<ApiResponse<AdminOrderView>> deliver(@PathVariable String id,
                                                               @RequestBody(required = false) DeliverInput input) {
        return ApiResponse.success(orders.deliver(id, input, SecurityUtils.currentUserId()), "Order delivered; stock added to the store");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiResponse<AdminOrderView>> cancel(@PathVariable String id, @RequestBody CancelInput input) {
        return ApiResponse.success(orders.cancelByAdmin(id, input == null ? null : input.reason(), SecurityUtils.currentUserId()),
                "Order cancelled");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/erp-sync")
    public ResponseEntity<ApiResponse<AdminOrderView>> erpSync(@PathVariable String id) {
        return ApiResponse.success(orders.erpResync(id), "ERPNext push done");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/stock-push")
    public ResponseEntity<ApiResponse<AdminOrderView>> stockPush(@PathVariable String id) {
        return ApiResponse.success(orders.retryStockPush(id), "Store stock checked");
    }
}
