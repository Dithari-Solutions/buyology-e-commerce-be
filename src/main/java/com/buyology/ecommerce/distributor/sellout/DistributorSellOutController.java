package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CsvImportView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.EditorData;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.OverviewView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportInput;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportView;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** Monthly sell-out reports: owner, buyer and logistics. */
@RestController
@RequestMapping("/api/distributor/sell-out")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorSellOutController {

    private final DistributorAccess access;
    private final SellOutService sellOut;

    public DistributorSellOutController(DistributorAccess access, SellOutService sellOut) {
        this.access = access;
        this.sellOut = sellOut;
    }

    @GetMapping("/overview")
    public ResponseEntity<ApiResponse<OverviewView>> overview() {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.overview(me.companyId()), "Sell-out");
    }

    @GetMapping("/reports")
    public ResponseEntity<ApiResponse<List<ReportView>>> reports() {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.list(me.companyId()), "Sell-out reports");
    }

    @GetMapping("/reports/{period}")
    public ResponseEntity<ApiResponse<ReportView>> report(@PathVariable String period) {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.get(me.companyId(), period), "Sell-out report");
    }

    @GetMapping("/editor-data")
    public ResponseEntity<ApiResponse<EditorData>> editorData() {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.editorData(me.companyId()), "Editor data");
    }

    @PutMapping("/reports/{period}/draft")
    public ResponseEntity<ApiResponse<ReportView>> draft(@PathVariable String period, @RequestBody ReportInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.saveDraft(me, period, input), "Draft saved");
    }

    @PostMapping("/reports/{period}/submit")
    public ResponseEntity<ApiResponse<ReportView>> submit(@PathVariable String period, @RequestBody ReportInput input) {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.submit(me, period, input), "Report submitted");
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<CsvImportView>> importCsv(@RequestPart("file") MultipartFile file,
                                                                @RequestParam("period") String period) {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ApiResponse.success(sellOut.importCsv(me, period, file), "File read");
    }

    @GetMapping("/reports/{period}/upload/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> uploadUrl(@PathVariable String period) {
        DistributorPrincipal me = access.require(DistributorAction.SELL_OUT_SUBMIT);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", sellOut.uploadUrl(me.companyId(), period)));
    }
}
