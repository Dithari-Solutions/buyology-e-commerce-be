package com.buyology.ecommerce.distributor.support;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.support.SupportDtos.AdminTicketView;
import com.buyology.ecommerce.distributor.support.SupportDtos.AssignInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.AssigneeView;
import com.buyology.ecommerce.distributor.support.SupportDtos.MessageInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.ResolveInput;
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

/** Dithari's support inbox for distributor tickets. */
@RestController
@RequestMapping("/api/admin/distributor-support")
public class AdminSupportController {

    private final SupportService support;

    public AdminSupportController(SupportService support) {
        this.support = support;
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW_SUPPORT)
    @GetMapping("/tickets")
    public ResponseEntity<ApiResponse<List<AdminTicketView>>> list(@RequestParam(required = false) String status,
                                                                   @RequestParam(required = false) UUID companyId,
                                                                   @RequestParam(required = false) String priority,
                                                                   @RequestParam(required = false) String assignee,
                                                                   @RequestParam(required = false) Boolean overdue,
                                                                   @RequestParam(required = false) String q) {
        return ApiResponse.success(support.adminList(status, companyId, priority, assignee, overdue, q), "Tickets");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW_SUPPORT)
    @GetMapping("/tickets/{id}")
    public ResponseEntity<ApiResponse<AdminTicketView>> get(@PathVariable String id) {
        return ApiResponse.success(support.adminGet(id), "Ticket");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE_SUPPORT)
    @PostMapping("/tickets/{id}/reply")
    public ResponseEntity<ApiResponse<AdminTicketView>> reply(@PathVariable String id, @RequestBody MessageInput input) {
        return ApiResponse.success(support.staffReply(id, input), "Reply sent");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE_SUPPORT)
    @PostMapping("/tickets/{id}/resolve")
    public ResponseEntity<ApiResponse<AdminTicketView>> resolve(@PathVariable String id, @RequestBody(required = false) ResolveInput input) {
        return ApiResponse.success(support.resolve(id, input), "Ticket resolved");
    }

    @PreAuthorize(ProgrammeAdminGuards.MANAGE_SUPPORT)
    @PostMapping("/tickets/{id}/assign")
    public ResponseEntity<ApiResponse<AdminTicketView>> assign(@PathVariable String id, @RequestBody AssignInput input) {
        return ApiResponse.success(support.assign(id, input == null ? null : input.assigneeUserId()), "Ticket assigned");
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW_SUPPORT)
    @GetMapping("/tickets/{id}/attachments/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> attachmentUrl(@PathVariable String id, @PathVariable UUID fileId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", support.adminAttachmentUrl(id, fileId)));
    }

    @PreAuthorize(ProgrammeAdminGuards.VIEW_SUPPORT)
    @GetMapping("/assignees")
    public ResponseEntity<ApiResponse<List<AssigneeView>>> assignees() {
        return ApiResponse.success(support.assignees(), "Assignees");
    }
}
