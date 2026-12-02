package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.InviteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.LevelInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ManagerView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.NoteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.PriceLevelsInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ReasonInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerConfigView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerDetailView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerRowView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerUpdate;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerView;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The distributor's reseller network. Viewing: owner and buyer; managing: owner only. */
@RestController
@RequestMapping("/api/distributor/resellers")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorResellerController {

    private final DistributorAccess access;
    private final ResellerService resellers;

    public DistributorResellerController(DistributorAccess access, ResellerService resellers) {
        this.access = access;
        this.resellers = resellers;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<ResellerRowView>>> list() {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_VIEW);
        return ApiResponse.success(resellers.list(me.companyId()), "Resellers");
    }

    @GetMapping("/config")
    public ResponseEntity<ApiResponse<ResellerConfigView>> config() {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_VIEW);
        return ApiResponse.success(resellers.config(me.companyId()), "Reseller settings");
    }

    @PutMapping("/config/price-levels")
    public ResponseEntity<ApiResponse<ResellerConfigView>> priceLevels(@RequestBody PriceLevelsInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.setPriceLevels(me, input), "Price levels saved");
    }

    @GetMapping("/account-managers")
    public ResponseEntity<ApiResponse<List<ManagerView>>> managers() {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_VIEW);
        return ApiResponse.success(resellers.managers(me.companyId()), "Account managers");
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export() {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_VIEW);
        byte[] csv = resellers.exportCsv(me.companyId()).getBytes(StandardCharsets.UTF_8);
        String name = "resellers-" + ProgrammeCalendar.dateOf(Instant.now()) + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(csv);
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<ResellerDetailView>> get(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_VIEW);
        return ApiResponse.success(resellers.get(me.companyId(), id), "Reseller");
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ResellerView>> invite(@RequestBody InviteInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.created(resellers.invite(me, input), "Invite sent");
    }

    @PatchMapping("/{id}")
    public ResponseEntity<ApiResponse<ResellerView>> update(@PathVariable UUID id, @RequestBody ResellerUpdate input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.update(me, id, input), "Reseller saved");
    }

    @PostMapping("/{id}/resend-invite")
    public ResponseEntity<ApiResponse<ResellerView>> resend(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.resendInvite(me, id), "Invite sent again");
    }

    @PostMapping("/{id}/activate")
    public ResponseEntity<ApiResponse<ResellerView>> activate(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.activate(me, id), "Reseller joined");
    }

    @PostMapping("/{id}/price-level")
    public ResponseEntity<ApiResponse<ResellerView>> level(@PathVariable UUID id, @RequestBody LevelInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.changeLevel(me, id, input), "Price level changed");
    }

    @PostMapping("/{id}/suspend")
    public ResponseEntity<ApiResponse<ResellerView>> suspend(@PathVariable UUID id, @RequestBody ReasonInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.suspend(me, id, input), "Reseller suspended");
    }

    @PostMapping("/{id}/reactivate")
    public ResponseEntity<ApiResponse<ResellerView>> reactivate(@PathVariable UUID id, @RequestBody ReasonInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        return ApiResponse.success(resellers.reactivate(me, id, input), "Reseller reactivated");
    }

    @PostMapping("/{id}/notes")
    public ResponseEntity<ApiResponse<ResellerView>> note(@PathVariable UUID id, @RequestBody NoteInput input) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_VIEW);
        return ApiResponse.success(resellers.addNote(me, id, input), "Note added");
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.RESELLERS_MANAGE);
        resellers.delete(me, id);
        return ApiResponse.success(null, "Reseller removed");
    }
}
