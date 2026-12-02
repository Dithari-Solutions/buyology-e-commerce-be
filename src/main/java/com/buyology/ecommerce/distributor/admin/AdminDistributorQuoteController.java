package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.AdminQuoteView;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.DeclineInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.MessageInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.OfferInput;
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

/** Dithari's B2B desk: distributor quote requests, offers, declines and the thread. */
@RestController
@RequestMapping("/api/admin/distributor-quotes")
public class AdminDistributorQuoteController {

    private final DistributorQuoteService quotes;

    public AdminDistributorQuoteController(DistributorQuoteService quotes) {
        this.quotes = quotes;
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping
    public ResponseEntity<ApiResponse<List<AdminQuoteView>>> list(@RequestParam(required = false) UUID companyId,
                                                                  @RequestParam(required = false) String status) {
        return ApiResponse.success(quotes.adminList(companyId, status), "Quotes");
    }

    @PreAuthorize(AdminGuards.VIEW_ORDERS)
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AdminQuoteView>> get(@PathVariable String id) {
        return ApiResponse.success(quotes.adminGet(id), "Quote");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/offer")
    public ResponseEntity<ApiResponse<AdminQuoteView>> offer(@PathVariable String id, @RequestBody OfferInput input) {
        return ApiResponse.success(quotes.offer(id, input, SecurityUtils.currentUserId()), "Offer sent");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/decline")
    public ResponseEntity<ApiResponse<AdminQuoteView>> decline(@PathVariable String id, @RequestBody DeclineInput input) {
        return ApiResponse.success(quotes.adminDecline(id, input, SecurityUtils.currentUserId()), "Quote declined");
    }

    @PreAuthorize(AdminGuards.MANAGE_ORDERS)
    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<AdminQuoteView>> message(@PathVariable String id, @RequestBody MessageInput input) {
        return ApiResponse.success(quotes.adminMessage(id, input, SecurityUtils.currentUserId()), "Message sent");
    }
}
