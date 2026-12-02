package com.buyology.ecommerce.distributor.payment.controller;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.BankDetailsView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.BankTransferInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.BankTransferView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.CardPaymentView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.IntentInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.PaymentConfigView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.PaymentIntentView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.ProofRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.payment.service.DistributorBankTransferService;
import com.buyology.ecommerce.distributor.payment.service.DistributorFileService;
import com.buyology.ecommerce.distributor.payment.service.DistributorStripeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Bank details, card payments (Stripe PaymentIntents), proof uploads and bank transfers. */
@RestController
@RequestMapping("/api/distributor")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorPaymentController {

    private final DistributorAccess access;
    private final DistributorProperties props;
    private final StripeProperties stripe;
    private final DistributorStripeService stripeService;
    private final DistributorFileService fileService;
    private final DistributorBankTransferService transfers;
    private final ObjectMapper objectMapper;
    private final com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy;

    public DistributorPaymentController(DistributorAccess access, DistributorProperties props, StripeProperties stripe,
                                        DistributorStripeService stripeService, DistributorFileService fileService,
                                        DistributorBankTransferService transfers, ObjectMapper objectMapper,
                                        com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy) {
        this.policy = policy;
        this.access = access;
        this.props = props;
        this.stripe = stripe;
        this.stripeService = stripeService;
        this.fileService = fileService;
        this.transfers = transfers;
        this.objectMapper = objectMapper;
    }

    // ── details and config ───────────────────────────────────────────────────────

    @GetMapping("/payments/bank-details")
    public ResponseEntity<ApiResponse<BankDetailsView>> bankDetails() {
        access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(bankDetails(props), "Bank details");
    }

    @GetMapping("/payments/config")
    public ResponseEntity<ApiResponse<PaymentConfigView>> config() {
        access.require(DistributorAction.PROFILE_VIEW);
        return ApiResponse.success(new PaymentConfigView(stripe.isUsable(),
                stripe.isUsable() && !stripe.getPublishableKey().isBlank() ? stripe.getPublishableKey() : null,
                props.getCurrency(), props.getBankTransferDueDays()), "Payment settings");
    }

    public static BankDetailsView bankDetails(DistributorProperties props) {
        DistributorProperties.Bank bank = props.getBank();
        return new BankDetailsView(bank.getBankName(), bank.getAccountName(), bank.getIban(), bank.getSwift(),
                bank.getCurrency(), bank.getBankAddress(), bank.isTestDetails());
    }

    // ── card ─────────────────────────────────────────────────────────────────────

    @PostMapping("/payments/intents")
    public ResponseEntity<ApiResponse<PaymentIntentView>> createIntent(@RequestBody IntentInput input) {
        DistributorPrincipal me = access.requireAny(DistributorAction.INVOICES_PAY, DistributorAction.CHECKOUT,
                DistributorAction.ORDERS_APPROVE);
        return ResponseEntity.status(201).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(201, "Payment started", stripeService.createIntent(me, input)));
    }

    @GetMapping("/payments")
    public ResponseEntity<ApiResponse<List<CardPaymentView>>> cardPayments() {
        DistributorPrincipal me = access.require(DistributorAction.PAYMENTS_VIEW);
        return ApiResponse.success(stripeService.list(me.companyId()), "Card payments");
    }

    /** Polled after Stripe.js confirmed the payment, until it is recorded (or failed or cancelled). */
    @GetMapping("/payments/intents/{id}/status")
    public ResponseEntity<ApiResponse<com.buyology.ecommerce.distributor.payment.PaymentDtos.IntentStatusView>> intentStatus(
            @PathVariable String id) {
        DistributorPrincipal me = access.current();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "Card payment status", stripeService.status(me, id)));
    }

    @GetMapping("/payments/{id}")
    public ResponseEntity<ApiResponse<CardPaymentView>> cardPayment(@PathVariable String id) {
        DistributorPrincipal me = access.current();
        return ApiResponse.success(stripeService.get(me, id), "Card payment");
    }

    // ── proofs ───────────────────────────────────────────────────────────────────

    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<StoredFileView>> upload(@RequestPart("file") MultipartFile file,
                                                              @RequestParam(value = "purpose", required = false) String purpose) {
        DistributorPrincipal me = transferSubmitter();
        return ApiResponse.created(fileService.upload(me, file, purpose), "File uploaded");
    }

    @GetMapping("/files/{id}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> fileUrl(@PathVariable UUID id) {
        DistributorPrincipal me = transferReader();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "File link", fileService.url(me.companyId(), id)));
    }

    // ── bank transfers ───────────────────────────────────────────────────────────

    @PostMapping(value = "/bank-transfers", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<BankTransferView>> submit(@RequestBody BankTransferInput input) {
        DistributorPrincipal me = transferSubmitter();
        return ApiResponse.created(transfers.submit(me, input), "Transfer submitted");
    }

    /** The same, in one request: part {@code data} is the JSON without proofs, parts {@code files} are 1–3 proofs. */
    @PostMapping(value = "/bank-transfers", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<BankTransferView>> submitWithFiles(@RequestPart("data") String data,
                                                                         @RequestPart("files") List<MultipartFile> files) {
        DistributorPrincipal me = transferSubmitter();
        BankTransferInput input;
        try {
            input = objectMapper.readValue(data, BankTransferInput.class);
        } catch (Exception e) {
            throw DistributorException.invalid("data", "The transfer details are not valid JSON");
        }
        if (files == null || files.isEmpty()) throw DistributorException.badRequest("transfer_proof_required", "Attach a proof");
        if (files.size() > DistributorBankTransferService.MAX_PROOFS) {
            throw DistributorException.badRequest("transfer_proof_too_many", "At most 3 proofs");
        }
        List<ProofRef> proofs = new ArrayList<>();
        for (MultipartFile file : files) {
            proofs.add(new ProofRef(fileService.upload(me, file, "bank_transfer_proof").id()));
        }
        BankTransferInput withProofs = new BankTransferInput(input.invoiceIds(), input.amountSent(), input.transferDate(),
                input.senderBank(), input.accountHolder(), input.bankReference(), proofs, input.note(), input.resubmissionOf());
        return ApiResponse.created(transfers.submit(me, withProofs), "Transfer submitted");
    }

    @GetMapping("/bank-transfers")
    public ResponseEntity<ApiResponse<List<BankTransferView>>> list(@RequestParam(required = false) String status) {
        DistributorPrincipal me = transferReader();
        return ApiResponse.success(transfers.list(me.companyId(), status), "Bank transfers");
    }

    @GetMapping("/bank-transfers/{id}")
    public ResponseEntity<ApiResponse<BankTransferView>> get(@PathVariable String id) {
        DistributorPrincipal me = transferReader();
        return ApiResponse.success(transfers.get(me.companyId(), id), "Bank transfer");
    }

    @PostMapping("/bank-transfers/{id}/withdraw")
    public ResponseEntity<ApiResponse<BankTransferView>> withdraw(@PathVariable String id) {
        DistributorPrincipal me = transferSubmitter();
        return ApiResponse.success(transfers.withdraw(me, id), "Transfer withdrawn");
    }

    @GetMapping("/bank-transfers/{id}/proofs/{fileId}/url")
    public ResponseEntity<ApiResponse<SignedUrlView>> proofUrl(@PathVariable String id, @PathVariable UUID fileId) {
        DistributorPrincipal me = transferReader();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ApiResponse<>(200, "Proof link", transfers.proofUrl(me.companyId(), id, fileId)));
    }

    // ── who may handle bank-transfer proofs ─────────────────────────────────────

    /**
     * Owners and finance; and buyers too when the owner allows it (DISTRIBUTOR_BUYER_CAN_SUBMIT_PROOF, off by
     * default). The policy is read on every request, so switching it off takes effect at once.
     */
    private DistributorPrincipal transferSubmitter() {
        DistributorPrincipal me = access.current();
        if (me.can(DistributorAction.INVOICES_PAY) || buyerMaySubmit(me)) return me;
        throw com.buyology.ecommerce.distributor.common.DistributorException.forbidden();
    }

    /** Who may read transfers and their proofs: payments readers, and the buyers allowed to submit them. */
    private DistributorPrincipal transferReader() {
        DistributorPrincipal me = access.current();
        if (me.can(DistributorAction.INVOICES_PAY) || me.can(DistributorAction.PAYMENTS_VIEW) || buyerMaySubmit(me)) return me;
        throw com.buyology.ecommerce.distributor.common.DistributorException.forbidden();
    }

    private boolean buyerMaySubmit(DistributorPrincipal me) {
        return policy.isBuyerCanSubmitProof()
                && me.role() == com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role.BUYER;
    }
}
