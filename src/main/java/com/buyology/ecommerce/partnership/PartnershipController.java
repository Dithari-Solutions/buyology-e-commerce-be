package com.buyology.ecommerce.partnership;

import com.buyology.ecommerce.common.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;

@RestController
public class PartnershipController {
    private final PartnershipRequestService service;
    private final TurnstileVerifier turnstile;
    public PartnershipController(PartnershipRequestService service, TurnstileVerifier turnstile) { this.service=service; this.turnstile=turnstile; }
    @PostMapping("/api/partnership/requests")
    public ResponseEntity<ApiResponse<PartnershipRequestService.Receipt>> submit(@Valid @RequestBody PartnershipApplication application,
            @RequestHeader(value=TurnstileVerifier.HEADER, required=false) String turnstileToken) {
        // A bot filled the hidden field. It gets exactly what a person gets, so it has nothing to learn
        // and no reason to retry, and nothing is saved or emailed.
        if (application.isHoneypotFilled()) {
            return ApiResponse.created(new PartnershipRequestService.Receipt(application.requestId()),"Partnership request received");
        }
        turnstile.verify(turnstileToken);
        return ApiResponse.created(service.submit(application),"Partnership request received");
    }
    @GetMapping("/api/admin/partnership/requests")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('CUSTOMER_SUPPORT') or @rbacPolicy.legacyAdmin()")
    public ResponseEntity<ApiResponse<PartnershipRequestService.RequestPage>> list(@RequestParam(defaultValue="0") int page, @RequestParam(required=false) String market) {
        return ApiResponse.success(service.list(page,market),"Partnership requests fetched");
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleRequestError(ResponseStatusException exception) {
        return ApiResponse.failure(exception.getStatusCode(), exception.getReason());
    }
    public record StatusUpdate(@NotBlank @Pattern(regexp="NEW|REVIEWED|RESPONDED") String status, @Size(max=5000) String adminNotes) {}
    @PatchMapping("/api/admin/partnership/requests/{id}/status")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('CUSTOMER_SUPPORT') or @rbacPolicy.legacyAdmin()")
    public ResponseEntity<ApiResponse<PartnershipRequestService.Detail>> update(@PathVariable UUID id, @Valid @RequestBody StatusUpdate update) {
        return ApiResponse.success(service.update(id,update.status(),update.adminNotes()),"Partnership request updated");
    }
    /** Erases an application for good, for example when the applicant asks. Super admins only: it cannot be undone. */
    @DeleteMapping("/api/admin/partnership/requests/{id}")
    @PreAuthorize("hasRole('SUPERADMIN')")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID id) {
        service.delete(id);
        return ApiResponse.success(null,"Partnership request deleted");
    }
}
