package com.buyology.ecommerce.distributor.quote;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.AcceptInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.AcceptedView;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.CounterInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.DeclineInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.MessageInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.NewQuoteInput;
import com.buyology.ecommerce.distributor.quote.DistributorQuoteService.QuoteView;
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

/** Quote requests: asked, answered, countered, accepted (placing the order) or declined. */
@RestController
@RequestMapping("/api/distributor/quotes")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorQuoteController {

    private final DistributorAccess access;
    private final DistributorQuoteService quotes;

    public DistributorQuoteController(DistributorAccess access, DistributorQuoteService quotes) {
        this.access = access;
        this.quotes = quotes;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<QuoteView>>> list(@RequestParam(required = false) String status) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ApiResponse.success(quotes.list(me.companyId(), status), "Quotes");
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<QuoteView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.ORDERS_VIEW);
        return ApiResponse.success(quotes.get(me.companyId(), id), "Quote");
    }

    @PostMapping
    public ResponseEntity<ApiResponse<QuoteView>> request(@RequestBody NewQuoteInput input) {
        DistributorPrincipal me = access.require(DistributorAction.QUOTES_MANAGE);
        return ApiResponse.created(quotes.request(me, input), "Quote requested");
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<QuoteView>> message(@PathVariable String id, @RequestBody MessageInput input) {
        DistributorPrincipal me = access.require(DistributorAction.QUOTES_MANAGE);
        return ApiResponse.success(quotes.message(me, id, input), "Message sent");
    }

    @PostMapping("/{id}/counter")
    public ResponseEntity<ApiResponse<QuoteView>> counter(@PathVariable String id, @RequestBody CounterInput input) {
        DistributorPrincipal me = access.require(DistributorAction.QUOTES_MANAGE);
        return ApiResponse.success(quotes.counter(me, id, input), "Counter-offer sent");
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<ApiResponse<AcceptedView>> accept(@PathVariable String id, @RequestBody AcceptInput input) {
        DistributorPrincipal me = access.require(DistributorAction.QUOTES_MANAGE);
        return ApiResponse.created(quotes.accept(me, id, input), "Quote accepted and ordered");
    }

    @PostMapping("/{id}/decline")
    public ResponseEntity<ApiResponse<QuoteView>> decline(@PathVariable String id,
                                                          @RequestBody(required = false) DeclineInput input) {
        DistributorPrincipal me = access.require(DistributorAction.QUOTES_MANAGE);
        return ApiResponse.success(quotes.decline(me, id, input), "Quote declined");
    }
}
