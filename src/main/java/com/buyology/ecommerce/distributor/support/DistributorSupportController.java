package com.buyology.ecommerce.distributor.support;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.support.SupportDtos.MessageInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.NewTicketInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.TicketView;
import org.springframework.http.HttpHeaders;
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

/** Support tickets with Dithari: every role. Tickets are shared by the whole company. */
@RestController
@RequestMapping("/api/distributor/support/tickets")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorSupportController {

    private final DistributorAccess access;
    private final SupportService support;

    public DistributorSupportController(DistributorAccess access, SupportService support) {
        this.access = access;
        this.support = support;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<TicketView>>> list(@RequestParam(required = false) String status) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ApiResponse.success(support.list(me.companyId(), status), "Tickets");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<TicketView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ApiResponse.success(support.get(me.companyId(), id), "Ticket");
    }

    @PostMapping
    public ResponseEntity<ApiResponse<TicketView>> create(@RequestBody NewTicketInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ApiResponse.created(support.create(me, input), "Ticket opened");
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<TicketView>> reply(@PathVariable String id, @RequestBody MessageInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ApiResponse.success(support.reply(me, id, input), "Reply sent");
    }

    @PostMapping("/{id}/reopen")
    public ResponseEntity<ApiResponse<TicketView>> reopen(@PathVariable String id, @RequestBody MessageInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ApiResponse.success(support.reopen(me, id, input), "Ticket reopened");
    }

    @PostMapping("/{id}/close")
    public ResponseEntity<ApiResponse<TicketView>> close(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ApiResponse.success(support.close(me, id), "Ticket closed");
    }

    @GetMapping("/{id}/attachments/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> attachmentUrl(@PathVariable String id, @PathVariable UUID fileId) {
        DistributorPrincipal me = access.require(DistributorAction.SUPPORT_USE);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", support.attachmentUrl(me.companyId(), id, fileId)));
    }
}
