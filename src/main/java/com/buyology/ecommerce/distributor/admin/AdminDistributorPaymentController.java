package com.buyology.ecommerce.distributor.admin;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.billing.BillingDtos.AdminInvoiceView;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.AdminBankTransferView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.AdminPaymentConfigView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.ApproveTransferInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.CardPaymentView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.RejectTransferInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.controller.DistributorPaymentController;
import com.buyology.ecommerce.distributor.payment.service.DistributorBankTransferService;
import com.buyology.ecommerce.distributor.payment.service.DistributorStripeService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Distributor money for Dithari staff: bank-transfer review, invoices and card payments. */
@RestController
@RequestMapping("/api/admin/distributor-payments")
public class AdminDistributorPaymentController {

    private final DistributorBankTransferService transfers;
    private final DistributorStripeService stripeService;
    private final DistributorInvoiceService invoiceService;
    private final DistributorInvoiceRepository invoices;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DistributorProperties props;
    private final StripeProperties stripe;
    private final String apiBaseUrl;

    public AdminDistributorPaymentController(DistributorBankTransferService transfers, DistributorStripeService stripeService,
                                             DistributorInvoiceService invoiceService, DistributorInvoiceRepository invoices,
                                             DistributorCompanyRepository companies, CountryRepository countries,
                                             DistributorProperties props, StripeProperties stripe,
                                             @Value("${app.api-base-url:https://api.buyology.online}") String apiBaseUrl) {
        this.transfers = transfers;
        this.stripeService = stripeService;
        this.invoiceService = invoiceService;
        this.invoices = invoices;
        this.companies = companies;
        this.countries = countries;
        this.props = props;
        this.stripe = stripe;
        this.apiBaseUrl = apiBaseUrl;
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/bank-transfers")
    public ResponseEntity<ApiResponse<List<AdminBankTransferView>>> transfers(@RequestParam(required = false) UUID companyId,
                                                                              @RequestParam(required = false) String status) {
        return ApiResponse.success(transfers.adminList(companyId, status), "Bank transfers");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/bank-transfers/{id}")
    public ResponseEntity<ApiResponse<AdminBankTransferView>> transfer(@PathVariable String id) {
        return ApiResponse.success(transfers.adminGet(id), "Bank transfer");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/bank-transfers/{id}/proofs/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> proof(@PathVariable String id, @PathVariable UUID fileId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "Proof link", transfers.adminProofUrl(id, fileId)));
    }

    @PreAuthorize(AdminGuards.MANAGE_PAYMENTS)
    @PostMapping("/bank-transfers/{id}/start-review")
    public ResponseEntity<ApiResponse<AdminBankTransferView>> startReview(@PathVariable String id) {
        return ApiResponse.success(transfers.startReview(id, SecurityUtils.currentUserId()), "Review started");
    }

    @PreAuthorize(AdminGuards.MANAGE_PAYMENTS)
    @PostMapping("/bank-transfers/{id}/approve")
    public ResponseEntity<ApiResponse<AdminBankTransferView>> approve(@PathVariable String id,
                                                                      @RequestBody ApproveTransferInput input) {
        return ApiResponse.success(transfers.approve(id, input == null ? null : input.amountReceived(),
                SecurityUtils.currentUserId()), "Transfer approved");
    }

    @PreAuthorize(AdminGuards.MANAGE_PAYMENTS)
    @PostMapping("/bank-transfers/{id}/reject")
    public ResponseEntity<ApiResponse<AdminBankTransferView>> reject(@PathVariable String id,
                                                                     @RequestBody RejectTransferInput input) {
        return ApiResponse.success(transfers.reject(id, input == null ? null : input.reason(), input == null ? null : input.note(),
                SecurityUtils.currentUserId()), "Transfer rejected");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/invoices")
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<List<AdminInvoiceView>>> invoices(@RequestParam(required = false) UUID companyId,
                                                                        @RequestParam(required = false) String status) {
        DistributorInvoice.Status filter = null;
        if (status != null && !status.isBlank()) {
            try {
                filter = DistributorInvoice.Status.valueOf(status.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw DistributorException.invalid("status", "status must be open, paid or void");
            }
        }
        return ApiResponse.success(adminInvoices(invoices.findForAdmin(companyId, filter, PageRequest.of(0, 500))), "Invoices");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/invoices/{id}")
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<AdminInvoiceView>> invoice(@PathVariable String id) {
        DistributorInvoice invoice = (id.length() == 36 ? invoices.findById(UUID.fromString(id)) : invoices.findByNumber(id))
                .orElseThrow(DistributorException::notFound);
        return ApiResponse.success(adminInvoices(List.of(invoice)).get(0), "Invoice");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/card-payments")
    public ResponseEntity<ApiResponse<List<CardPaymentView>>> cardPayments(@RequestParam(required = false) UUID companyId) {
        return ApiResponse.success(stripeService.adminList(companyId), "Card payments");
    }

    @PreAuthorize(AdminGuards.VIEW_PAYMENTS)
    @GetMapping("/config")
    public ResponseEntity<ApiResponse<AdminPaymentConfigView>> config() {
        String base = apiBaseUrl == null ? "" : apiBaseUrl.replaceAll("/+$", "");
        return ApiResponse.success(new AdminPaymentConfigView(stripe.isEnabled(), stripe.isUsable(),
                base + "/api/payments/stripe/webhook", DistributorPaymentController.bankDetails(props)), "Payment settings");
    }

    private List<AdminInvoiceView> adminInvoices(List<DistributorInvoice> list) {
        Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorInvoice::getCompanyId).distinct().toList())
                .stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId).distinct().toList())
                .stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        var views = invoiceService.views(list);
        return java.util.stream.IntStream.range(0, list.size()).mapToObj(i -> {
            DistributorCompany company = byId.get(list.get(i).getCompanyId());
            return new AdminInvoiceView(views.get(i), company == null ? null
                    : new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId())));
        }).toList();
    }
}
