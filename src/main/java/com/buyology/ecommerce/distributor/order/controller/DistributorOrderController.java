package com.buyology.ecommerce.distributor.order.controller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.order.OrderDtos.ApprovalDecisionView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ApprovalView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.QuoteView;
import com.buyology.ecommerce.distributor.order.OrderDtos.RejectInput;
import com.buyology.ecommerce.distributor.order.service.DistributorApprovalService;
import com.buyology.ecommerce.distributor.order.service.DistributorCheckoutService;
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

/** Checkout (quote, order, approval request), orders and approvals. The server prices everything. */
@RestController
@RequestMapping("/api/distributor")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorOrderController {

    private final DistributorAccess access;
    private final DistributorCheckoutService checkout;
    private final DistributorOrderService orders;
    private final DistributorApprovalService approvals;

    public DistributorOrderController(DistributorAccess access, DistributorCheckoutService checkout,
                                      DistributorOrderService orders, DistributorApprovalService approvals) {
        this.access = access;
        this.checkout = checkout;
        this.orders = orders;
        this.approvals = approvals;
    }

    @PostMapping("/checkout/quote")
    public ResponseEntity<ApiResponse<QuoteView>> quote(@RequestBody CheckoutInput input) {
        DistributorPrincipal me = access.require(DistributorAction.CHECKOUT);
        return ApiResponse.success(checkout.quote(me, input), "Quote");
    }

    @PostMapping("/orders")
    public ResponseEntity<ApiResponse<OrderView>> place(@RequestBody CheckoutInput input) {
        DistributorPrincipal me = access.require(DistributorAction.CHECKOUT);
        return ApiResponse.created(checkout.placeOrder(me, input), "Order placed");
    }

    @GetMapping("/orders")
    public ResponseEntity<ApiResponse<List<OrderView>>> list(@RequestParam(required = false) String status) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ApiResponse.success(orders.list(me.companyId(), status), "Orders");
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<ApiResponse<OrderView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ApiResponse.success(orders.get(me.companyId(), id), "Order");
    }

    @PostMapping("/orders/{id}/cancel")
    public ResponseEntity<ApiResponse<OrderView>> cancel(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.CHECKOUT);
        return ApiResponse.success(orders.cancelByDistributor(me, id), "Order cancelled");
    }

    @PostMapping("/approvals")
    public ResponseEntity<ApiResponse<ApprovalView>> requestApproval(@RequestBody CheckoutInput input) {
        DistributorPrincipal me = access.require(DistributorAction.CHECKOUT);
        return ApiResponse.created(approvals.submit(me, input), "Approval requested");
    }

    @GetMapping("/approvals")
    public ResponseEntity<ApiResponse<List<ApprovalView>>> approvals(@RequestParam(required = false) String status,
                                                                     @RequestParam(required = false) Boolean mine) {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(approvals.list(me, status, mine), "Approval requests");
    }

    @GetMapping("/approvals/{id}")
    public ResponseEntity<ApiResponse<ApprovalView>> approval(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(approvals.get(me, id), "Approval request");
    }

    @PostMapping("/approvals/{id}/approve")
    public ResponseEntity<ApiResponse<ApprovalDecisionView>> approve(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_APPROVE);
        return ApiResponse.success(approvals.approve(me, id), "Approved and placed");
    }

    @PostMapping("/approvals/{id}/reject")
    public ResponseEntity<ApiResponse<ApprovalView>> reject(@PathVariable String id, @RequestBody RejectInput input) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_APPROVE);
        return ApiResponse.success(approvals.reject(me, id, input == null ? null : input.reason()), "Request declined");
    }
}
