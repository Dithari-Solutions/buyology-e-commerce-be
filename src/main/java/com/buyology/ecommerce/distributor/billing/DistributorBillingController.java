package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.BillingDtos.CreditSummaryView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.InvoiceView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.StatementView;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/** Invoices, the statement of account and the credit summary. */
@RestController
@RequestMapping("/api/distributor")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorBillingController {

    private final DistributorAccess access;
    private final DistributorInvoiceService invoices;
    private final DistributorCompanyRepository companies;

    public DistributorBillingController(DistributorAccess access, DistributorInvoiceService invoices,
                                        DistributorCompanyRepository companies) {
        this.access = access;
        this.invoices = invoices;
        this.companies = companies;
    }

    @GetMapping("/invoices")
    public ResponseEntity<ApiResponse<List<InvoiceView>>> list(@RequestParam(required = false) String status) {
        DistributorPrincipal me = access.require(DistributorAction.INVOICES_VIEW);
        return ApiResponse.success(invoices.list(me.companyId(), status), "Invoices");
    }

    @GetMapping("/invoices/{id}")
    public ResponseEntity<ApiResponse<InvoiceView>> get(@PathVariable String id) {
        DistributorPrincipal me = access.require(DistributorAction.INVOICES_VIEW);
        return ApiResponse.success(invoices.get(me.companyId(), id), "Invoice");
    }

    // GET /credit-notes moved to DistributorCreditNoteController (checkpoint 2: real credit notes).

    @GetMapping("/statement")
    public ResponseEntity<ApiResponse<StatementView>> statement(@RequestParam(required = false) String from,
                                                                @RequestParam(required = false) String to) {
        DistributorPrincipal me = access.require(DistributorAction.STATEMENTS_VIEW);
        LocalDate end = parse(to, LocalDate.now(), "to");
        LocalDate start = parse(from, end.minusDays(90), "from");
        if (start.isAfter(end) || start.isBefore(end.minusYears(5))) {
            throw DistributorException.invalid("from", "Choose a range of up to five years, from before to");
        }
        return ApiResponse.success(invoices.statement(me.companyId(), start, end), "Statement");
    }

    @GetMapping("/credit")
    public ResponseEntity<ApiResponse<CreditSummaryView>> credit() {
        DistributorPrincipal me = access.require(DistributorAction.CREDIT_VIEW);
        return ApiResponse.success(invoices.creditSummary(companies.findById(me.companyId())
                .orElseThrow(DistributorException::notFound)), "Credit");
    }

    private static LocalDate parse(String value, LocalDate fallback, String field) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw DistributorException.invalid(field, field + " must be YYYY-MM-DD");
        }
    }
}
