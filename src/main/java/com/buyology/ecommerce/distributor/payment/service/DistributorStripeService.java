package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoicePayment;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderCancelledEvent;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.CardPaymentView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.IntentInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.IntentStatusView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.PaymentIntentView;
import com.buyology.ecommerce.distributor.payment.domain.DistributorPaymentIntent;
import com.buyology.ecommerce.distributor.payment.repository.DistributorPaymentIntentRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorStripeEventRepository;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Card payments through Stripe PaymentIntents, created on the server for an amount the server computes,
 * and recorded only by the signed webhook, never by the browser.
 *
 * <p>The webhook is idempotent three times over: the event id is claimed once
 * ({@link DistributorStripeEventRepository#claim}), the intent is recorded once ({@code recordedAt}), and
 * the invoice payment is unique per invoice and PaymentIntent. Stripe's amount and currency must equal what
 * the intent was created for, or nothing is recorded.
 */
@Service
public class DistributorStripeService {

    private static final Logger log = LoggerFactory.getLogger(DistributorStripeService.class);
    private static final Set<String> FINISHED = Set.of("succeeded", "canceled");

    /** What the webhook answers. */
    public record WebhookOutcome(HttpStatus status, String outcome) {}

    private final StripeProperties stripe;
    private final StripeClient client;
    private final DistributorPaymentIntentRepository intents;
    private final DistributorStripeEventRepository stripeEvents;
    private final DistributorInvoiceRepository invoices;
    private final DistributorInvoiceService invoiceService;
    private final DistributorOrderRepository orders;
    private final DistributorOrderService orderService;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DistributorAudit audit;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes;
    private final com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy;
    /** When each intent was last re-read from Stripe by a poll, so polling cannot turn into a stream of API calls. */
    private final java.util.Map<String, Instant> lastChecked = new java.util.concurrent.ConcurrentHashMap<>();
    static final java.time.Duration POLL_GAP = java.time.Duration.ofSeconds(3);

    @Autowired
    public DistributorStripeService(StripeProperties stripe, StripeClient client, DistributorPaymentIntentRepository intents,
                                    DistributorStripeEventRepository stripeEvents, DistributorInvoiceRepository invoices,
                                    DistributorInvoiceService invoiceService, DistributorOrderRepository orders,
                                    DistributorOrderService orderService, DistributorCompanyRepository companies,
                                    CountryRepository countries, DistributorAudit audit, ObjectMapper objectMapper,
                                    PlatformTransactionManager transactionManager,
                                    com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes,
                                    com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy) {
        this(stripe, client, intents, stripeEvents, invoices, invoiceService, orders, orderService, companies, countries, audit,
                objectMapper, new TransactionTemplate(transactionManager), Clock.systemUTC(), creditNotes, policy);
    }

    DistributorStripeService(StripeProperties stripe, StripeClient client, DistributorPaymentIntentRepository intents,
                             DistributorStripeEventRepository stripeEvents, DistributorInvoiceRepository invoices,
                             DistributorInvoiceService invoiceService, DistributorOrderRepository orders,
                             DistributorOrderService orderService, DistributorCompanyRepository companies,
                             CountryRepository countries, DistributorAudit audit, ObjectMapper objectMapper,
                             TransactionTemplate tx, Clock clock,
                             com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes,
                             com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy) {
        this.creditNotes = creditNotes;
        this.policy = policy;
        this.stripe = stripe;
        this.client = client;
        this.intents = intents;
        this.stripeEvents = stripeEvents;
        this.invoices = invoices;
        this.invoiceService = invoiceService;
        this.orders = orders;
        this.orderService = orderService;
        this.companies = companies;
        this.countries = countries;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.tx = tx;
        this.clock = clock;
    }

    // ── creating an intent ───────────────────────────────────────────────────────

    public PaymentIntentView createIntent(DistributorPrincipal principal, IntentInput input) {
        if (!stripe.isUsable()) {
            throw DistributorException.conflict("card_payments_disabled", "Card payments are not available yet");
        }
        DistributorPaymentIntent.Purpose purpose = DistributorPaymentIntent.Purpose.fromApi(input == null ? null : input.purpose());
        if (purpose == null) throw DistributorException.invalid("purpose", "purpose must be order or invoices");
        if (purpose == DistributorPaymentIntent.Purpose.INVOICES ? !principal.can(DistributorAction.INVOICES_PAY)
                : !(principal.can(DistributorAction.CHECKOUT) || principal.can(DistributorAction.ORDERS_APPROVE))) {
            throw DistributorException.forbidden();
        }

        // Step 1, in its own transaction: decide what is owed and write the intent row.
        DistributorPaymentIntent pending = tx.execute(status -> {
            List<DistributorInvoice> targets;
            UUID orderId = null;
            if (purpose == DistributorPaymentIntent.Purpose.ORDER) {
                if (input.orderRef() == null || input.orderRef().isBlank()) throw DistributorException.invalid("orderRef", "orderRef is required");
                DistributorOrder order = orderService.find(principal.companyId(), input.orderRef().trim());
                if (order.getStatus() != DistributorOrderStatus.AWAITING_PAYMENT) {
                    throw DistributorException.conflict("already_paid", "This order is not waiting for a payment");
                }
                orderId = order.getId();
                targets = invoices.findByOrderId(order.getId()).map(List::of).orElse(List.of());
            } else {
                List<String> ids = input.invoiceIds() == null ? List.of() : input.invoiceIds();
                if (ids.isEmpty() || ids.size() > 50) throw DistributorException.invalid("invoiceIds", "Choose 1 to 50 invoices");
                targets = invoiceService.findAll(principal.companyId(), ids);
            }
            if (targets.isEmpty()) throw DistributorException.conflict("invoice_not_payable", "Nothing to pay");
            for (DistributorInvoice invoice : targets) {
                if (invoice.getStatus() != DistributorInvoice.Status.OPEN || invoice.balance().signum() <= 0) {
                    throw DistributorException.conflict(invoice.getStatus() == DistributorInvoice.Status.PAID ? "already_paid"
                            : "invoice_not_payable", "Invoice " + invoice.getNumber() + " cannot be paid").with("invoiceId", invoice.getNumber());
                }
            }
            BigDecimal amount = targets.stream().map(DistributorInvoice::balance).reduce(Money.ZERO, BigDecimal::add);
            if (amount.compareTo(Money.MAX_AMOUNT) > 0) throw DistributorException.conflict("invalid_amount", "The amount is too large for one card payment");

            DistributorPaymentIntent intent = new DistributorPaymentIntent();
            intent.setCompanyId(principal.companyId());
            intent.setPurpose(purpose);
            intent.setOrderId(orderId);
            intent.setInvoiceIds(new ArrayList<>(targets.stream().map(DistributorInvoice::getId).distinct().toList()));
            intent.setAmount(Money.of(amount));
            intent.setCurrency(targets.get(0).getCurrency());
            intent.setAmountMinor(Money.toMinor(amount, intent.getCurrency()));
            intent.setStatus("creating");
            intent.setCreatedByMemberId(principal.memberId());
            intent.setCreatedByName(principal.name());
            return intents.save(intent);
        });

        // Earlier unfinished intents for the same invoices would let one invoice be paid twice.
        cancelUnfinished(principal.companyId(), pending.getInvoiceIds(), pending.getId());

        // Step 2, no transaction held: Stripe.
        List<String> invoiceNumbers = invoiceNumbers(pending.getInvoiceIds());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("dithari_intent_id", pending.getId().toString());
        metadata.put("company_id", pending.getCompanyId().toString());
        metadata.put("purpose", purpose.api());
        metadata.put("invoices", cut(String.join(",", invoiceNumbers), 480));
        StripeClient.Intent created;
        try {
            created = client.createPaymentIntent(pending.getAmountMinor(), pending.getCurrency(),
                    "Dithari distributor payment " + cut(String.join(", ", invoiceNumbers), 200), metadata, pending.getId().toString());
        } catch (StripeClient.StripeException e) {
            tx.executeWithoutResult(status -> intents.findById(pending.getId()).ifPresent(row -> {
                row.setStatus("canceled");
                row.setFailureCode("create_failed");
                intents.save(row);
            }));
            throw new DistributorException(HttpStatus.BAD_GATEWAY, "processing_error", "The card payment could not be started. Try again.");
        }

        // Step 3: remember Stripe's id.
        DistributorPaymentIntent saved = tx.execute(status -> {
            DistributorPaymentIntent row = intents.findById(pending.getId()).orElseThrow();
            row.setStripePaymentIntentId(created.id());
            row.setStatus(created.status() == null ? "requires_payment_method" : created.status());
            return intents.save(row);
        });
        audit.success("DISTRIBUTOR_PAYMENT_INTENT_CREATE", DistributorAudit.PAYMENT_INTENT, saved.getId(),
                "amount", saved.getAmount(), "count", saved.getInvoiceIds().size());
        String orderRef = saved.getOrderId() == null ? null
                : orders.findById(saved.getOrderId()).map(DistributorOrder::getNumber).orElse(null);
        return new PaymentIntentView(created.id(), created.clientSecret(), saved.getAmount(), saved.getAmountMinor(),
                saved.getCurrency(), purpose.api(), invoiceNumbers, orderRef, saved.getStatus(), saved.getCreatedAt(),
                stripe.getPublishableKey().isBlank() ? null : stripe.getPublishableKey());
    }

    // ── reads ────────────────────────────────────────────────────────────────────

    public List<CardPaymentView> list(UUID companyId) {
        return tx.execute(status -> views(intents.findByCompanyIdOrderByCreatedAtDesc(companyId, PageRequest.of(0, 500)), false));
    }

    public CardPaymentView get(DistributorPrincipal principal, String stripeId) {
        return tx.execute(status -> {
            DistributorPaymentIntent intent = intents.findByStripePaymentIntentIdAndCompanyId(stripeId, principal.companyId())
                    .orElseThrow(DistributorException::notFound);
            if (!intent.getCreatedByMemberId().equals(principal.memberId()) && !principal.can(DistributorAction.PAYMENTS_VIEW)) {
                throw DistributorException.forbidden();
            }
            return views(List.of(intent), false).get(0);
        });
    }

    public List<CardPaymentView> adminList(UUID companyId) {
        return tx.execute(status -> views(intents.findForAdmin(companyId, PageRequest.of(0, 500)), true));
    }

    // ── polling after Stripe.js confirmed ────────────────────────────────────────

    /**
     * The intent's state for the dashboard, polled after {@code stripe.confirmPayment}. While the payment is not
     * recorded and not finished, the intent is re-read from Stripe with the secret key (at most every
     * {@link #POLL_GAP} per intent) and, when Stripe says it succeeded, recorded exactly as the webhook would:
     * the same checks (amount, currency, our intent id in the metadata) and the same idempotency, so a late
     * webhook finds it already recorded. Nothing the browser says is trusted.
     */
    public IntentStatusView status(DistributorPrincipal principal, String stripeId) {
        if (!stripe.isUsable()) {
            throw DistributorException.conflict("card_payments_disabled", "Card payments are not available yet");
        }
        DistributorPaymentIntent intent = tx.execute(status -> {
            DistributorPaymentIntent row = intents.findByStripePaymentIntentIdAndCompanyId(stripeId, principal.companyId())
                    .orElseThrow(DistributorException::notFound);
            if (!row.getCreatedByMemberId().equals(principal.memberId()) && !principal.can(DistributorAction.PAYMENTS_VIEW)) {
                throw DistributorException.forbidden();
            }
            return row;
        });
        Instant now = clock.instant();
        Instant last = lastChecked.get(stripeId);
        boolean due = last == null || !last.plus(POLL_GAP).isAfter(now);
        if (intent.getRecordedAt() == null && !FINISHED.contains(intent.getStatus()) && due) {
            lastChecked.put(stripeId, now);
            if (lastChecked.size() > 10_000) lastChecked.clear();
            try {
                JsonNode pi = client.retrievePaymentIntent(stripeId);
                String stripeStatus = pi.path("status").asText("");
                JsonNode card = pi.path("latest_charge").path("payment_method_details").path("card");
                tx.execute(s -> switch (stripeStatus) {
                    case "succeeded" -> succeeded(pi, card.path("brand").asText(null), card.path("last4").asText(null));
                    case "canceled" -> updateStatus(pi, "canceled", null);
                    case "requires_payment_method" -> updateStatus(pi, "requires_payment_method", failureCode(pi));
                    case "processing", "requires_action", "requires_confirmation" -> updateStatus(pi, stripeStatus, null);
                    default -> "ignored";
                });
            } catch (RuntimeException e) {
                // Stripe unreachable or the record raced the webhook: report what is stored; the next poll retries.
                log.info("[STRIPE] poll of {} did not complete: {}", stripeId, e.toString());
            }
        }
        return tx.execute(status -> {
            DistributorPaymentIntent row = intents.findById(intent.getId()).orElseThrow(DistributorException::notFound);
            List<String> invoiceNumbers = invoiceNumbers(row.getInvoiceIds());
            DistributorOrder order = row.getOrderId() == null ? null : orders.findById(row.getOrderId()).orElse(null);
            String paymentStatus = switch (row.getStatus()) {
                case "succeeded" -> "succeeded";
                case "canceled" -> "canceled";
                case "processing" -> "processing";
                case "requires_payment_method" -> row.getFailureCode() != null ? "failed" : "pending";
                default -> "pending";
            };
            return new IntentStatusView(row.getStripePaymentIntentId(), row.getStatus(), paymentStatus,
                    row.getRecordedAt() != null, row.getAmount(), row.getCurrency(), row.getPurpose().api(), invoiceNumbers,
                    order == null ? null : order.getNumber(), order == null ? null : order.getStatus().api(),
                    row.getFailureCode(), clock.instant());
        });
    }

    // ── webhook ──────────────────────────────────────────────────────────────────

    /** Handles one delivery of {@code POST /api/payments/stripe/webhook}. Never throws. */
    public WebhookOutcome handleWebhook(byte[] body, String signatureHeader) {
        if (!stripe.isUsable()) {
            return new WebhookOutcome(HttpStatus.SERVICE_UNAVAILABLE, "disabled");
        }
        StripeSignatureVerifier.Result check = StripeSignatureVerifier.verify(body, signatureHeader, stripe.getWebhookSecret(),
                stripe.getWebhookToleranceSeconds(), clock.instant().getEpochSecond());
        if (check != StripeSignatureVerifier.Result.VALID) {
            audit.failure("DISTRIBUTOR_STRIPE_WEBHOOK", "StripeWebhook", null, check.name().toLowerCase());
            log.warn("[STRIPE] webhook refused: {}", check);
            return new WebhookOutcome(HttpStatus.BAD_REQUEST, check.name().toLowerCase());
        }
        JsonNode event;
        try {
            event = objectMapper.readTree(body);
        } catch (Exception e) {
            return new WebhookOutcome(HttpStatus.BAD_REQUEST, "malformed");
        }
        String eventId = event.path("id").asText(null);
        String type = event.path("type").asText("");
        JsonNode object = event.path("data").path("object");
        String intentId = "payment_intent".equals(object.path("object").asText()) ? object.path("id").asText(null) : null;
        if (eventId == null || eventId.isBlank() || eventId.length() > 80) {
            return new WebhookOutcome(HttpStatus.BAD_REQUEST, "malformed");
        }

        // The card's brand and last four, from Stripe itself, before any transaction is open.
        String[] card = "payment_intent.succeeded".equals(type) && intentId != null ? cardOf(intentId) : new String[2];

        try {
            String outcome = tx.execute(status -> {
                int claimed = stripeEvents.claim(UUID.randomUUID(), eventId, cut(type, 80), cut(intentId, 80), clock.instant());
                if (claimed == 0) return "duplicate";
                String result = switch (type) {
                    case "payment_intent.succeeded" -> succeeded(object, card[0], card[1]);
                    case "payment_intent.payment_failed" -> updateStatus(object, "requires_payment_method", failureCode(object));
                    case "payment_intent.canceled" -> updateStatus(object, "canceled", null);
                    case "payment_intent.processing", "payment_intent.requires_action" -> updateStatus(object, object.path("status").asText(), null);
                    default -> "ignored";
                };
                stripeEvents.findByEventId(eventId).ifPresent(row -> {
                    row.setOutcome(cut(result, 40));
                    stripeEvents.save(row);
                });
                return result;
            });
            return new WebhookOutcome(HttpStatus.OK, outcome);
        } catch (RuntimeException e) {
            // Rolled back, claim included: Stripe retries and the next delivery starts clean.
            log.error("[STRIPE] webhook {} ({}) failed: {}", eventId, type, e.toString());
            return new WebhookOutcome(HttpStatus.INTERNAL_SERVER_ERROR, "error");
        }
    }

    private String succeeded(JsonNode pi, String brand, String last4) {
        String stripeId = pi.path("id").asText();
        DistributorPaymentIntent intent = intents.findByStripePaymentIntentId(stripeId).orElse(null);
        if (intent == null) {
            log.warn("[STRIPE] payment_intent.succeeded for an intent this backend did not create: {}", stripeId);
            return "unknown_intent";
        }
        if (intent.getRecordedAt() != null) return "already_recorded";
        String metadataId = pi.path("metadata").path("dithari_intent_id").asText("");
        if (!intent.getId().toString().equals(metadataId)) {
            log.error("[STRIPE] intent {} metadata does not match its row; not recorded", stripeId);
            return "metadata_mismatch";
        }
        long received = pi.hasNonNull("amount_received") ? pi.get("amount_received").asLong() : pi.path("amount").asLong(-1);
        String currency = pi.path("currency").asText("");
        if (received != intent.getAmountMinor() || !currency.equalsIgnoreCase(intent.getCurrency())) {
            log.error("[STRIPE] intent {} paid {} {} but was created for {} {}; not recorded", stripeId, received, currency,
                    intent.getAmountMinor(), intent.getCurrency());
            audit.failure("DISTRIBUTOR_STRIPE_WEBHOOK", DistributorAudit.PAYMENT_INTENT, intent.getId(), "amount_mismatch");
            return "amount_mismatch";
        }
        Instant now = clock.instant();
        List<DistributorInvoice> targets = invoices.findAllById(intent.getInvoiceIds());
        DistributorInvoiceService.Recorded recorded = invoiceService.record(targets, intent.getAmount(),
                new DistributorInvoiceService.PaymentSource(DistributorInvoicePayment.Method.CARD, stripeId, null, stripeId,
                        brand, last4, now));
        intent.setStatus("succeeded");
        intent.setSucceededAt(now);
        intent.setRecordedAt(now);
        intent.setUnapplied(recorded.allocation().unapplied());
        intent.setCardBrand(cut(brand, 30));
        intent.setCardLast4(cut(last4, 4));
        intents.save(intent);
        orderService.releaseAfterPayment(recorded.paidInFull(), stripeId);
        audit.success("DISTRIBUTOR_CARD_PAYMENT", DistributorAudit.PAYMENT_INTENT, intent.getId(), "amount", intent.getAmount(),
                "unapplied", intent.getUnapplied());
        if (recorded.allocation().unapplied().signum() > 0) {
            if (policy != null && policy.isOverpaymentToCredit() && creditNotes != null) {
                // The extra money is the distributor's: account credit (DISTRIBUTOR_OVERPAYMENT_TO_CREDIT), once
                // per PaymentIntent however often Stripe or a poll reports it.
                var credit = creditNotes.issue(new com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.Issue(
                        intent.getCompanyId(), com.buyology.ecommerce.distributor.billing.DistributorCreditNote.Source.OVERPAYMENT,
                        stripeId, recorded.allocation().unapplied(), intent.getCurrency(),
                        "Card payment " + stripeId + " beyond what its invoices still owed", null, null, null, intent.getId(),
                        null, "Dithari"));
                creditNotes.announce(credit, "card payment " + stripeId + " beyond what its invoices still owed");
            } else {
                log.warn("[STRIPE] intent {} paid {} more than its invoices still owed; refund it in Stripe", stripeId,
                        recorded.allocation().unapplied());
            }
        }
        return "recorded";
    }

    private String updateStatus(JsonNode pi, String status, String failureCode) {
        DistributorPaymentIntent intent = intents.findByStripePaymentIntentId(pi.path("id").asText()).orElse(null);
        if (intent == null) return "unknown_intent";
        if ("succeeded".equals(intent.getStatus())) return "already_recorded";
        intent.setStatus(cut(status, 40));
        if (failureCode != null) intent.setFailureCode(cut(failureCode, 80));
        intents.save(intent);
        return "updated";
    }

    private static String failureCode(JsonNode pi) {
        JsonNode error = pi.path("last_payment_error");
        String decline = error.path("decline_code").asText("");
        return decline.isBlank() ? error.path("code").asText(null) : decline;
    }

    /** Brand and last four of the card, best effort: a failure here never blocks recording the payment. */
    private String[] cardOf(String stripeId) {
        try {
            JsonNode card = client.retrievePaymentIntent(stripeId).path("latest_charge").path("payment_method_details").path("card");
            return new String[]{card.path("brand").asText(null), card.path("last4").asText(null)};
        } catch (RuntimeException e) {
            log.warn("[STRIPE] could not read the card of {}: {}", stripeId, e.getMessage());
            return new String[2];
        }
    }

    // ── cancelling ───────────────────────────────────────────────────────────────

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderCancelled(DistributorOrderCancelledEvent event) {
        try {
            List<DistributorPaymentIntent> open = tx.execute(status -> intents.findByOrderId(event.orderId()).stream()
                    .filter(DistributorPaymentIntent::isUnfinished).toList());
            if (open != null) open.forEach(this::cancelAtStripe);
        } catch (RuntimeException e) {
            log.warn("[STRIPE] could not cancel the card payments of order {}: {}", event.orderId(), e.toString());
        }
    }

    private void cancelUnfinished(UUID companyId, List<UUID> invoiceIds, UUID except) {
        List<DistributorPaymentIntent> open = tx.execute(status ->
                intents.findUnfinishedForInvoices(companyId, invoiceIds, FINISHED).stream()
                        .filter(intent -> !intent.getId().equals(except)).toList());
        if (open != null) open.forEach(this::cancelAtStripe);
    }

    private void cancelAtStripe(DistributorPaymentIntent intent) {
        String status = "canceled";
        if (intent.getStripePaymentIntentId() != null) {
            try {
                status = client.cancelPaymentIntent(intent.getStripePaymentIntentId());
            } catch (RuntimeException e) {
                // Already succeeded or already cancelled at Stripe: the webhook has the last word.
                log.info("[STRIPE] cancel of {} refused: {}", intent.getStripePaymentIntentId(), e.getMessage());
                return;
            }
        }
        String finalStatus = status == null ? "canceled" : status;
        tx.executeWithoutResult(s -> intents.findById(intent.getId()).ifPresent(row -> {
            if (!"succeeded".equals(row.getStatus())) {
                row.setStatus(finalStatus);
                intents.save(row);
            }
        }));
    }

    // ── views ────────────────────────────────────────────────────────────────────

    private List<String> invoiceNumbers(List<UUID> ids) {
        Map<UUID, String> numbers = invoices.findAllById(ids).stream()
                .collect(Collectors.toMap(DistributorInvoice::getId, DistributorInvoice::getNumber));
        return ids.stream().map(numbers::get).filter(java.util.Objects::nonNull).toList();
    }

    private List<CardPaymentView> views(List<DistributorPaymentIntent> list, boolean withCompany) {
        if (list.isEmpty()) return List.of();
        Map<UUID, String> invoiceNumbers = invoices.findAllById(list.stream().flatMap(i -> i.getInvoiceIds().stream()).distinct().toList())
                .stream().collect(Collectors.toMap(DistributorInvoice::getId, DistributorInvoice::getNumber));
        Map<UUID, String> orderNumbers = orders.findByIdIn(list.stream().map(DistributorPaymentIntent::getOrderId)
                        .filter(java.util.Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(DistributorOrder::getId, DistributorOrder::getNumber));
        Map<UUID, CompanyRef> companyRefs = Map.of();
        if (withCompany) {
            Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorPaymentIntent::getCompanyId)
                    .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
            Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId).distinct().toList())
                    .stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
            companyRefs = byId.values().stream().collect(Collectors.toMap(DistributorCompany::getId,
                    c -> new CompanyRef(c.getId(), c.getName(), codes.get(c.getCountryId()))));
        }
        Map<UUID, CompanyRef> refs = companyRefs;
        return list.stream().map(intent -> new CardPaymentView(intent.getStripePaymentIntentId(), intent.getStripePaymentIntentId(),
                intent.getSucceededAt() != null ? intent.getSucceededAt() : intent.getCreatedAt(), intent.getAmount(),
                intent.getCurrency(), displayStatus(intent), intent.getCardBrand(), intent.getCardLast4(), intent.getPurpose().api(),
                intent.getInvoiceIds().stream().map(invoiceNumbers::get).filter(java.util.Objects::nonNull).toList(),
                intent.getOrderId() == null ? null : orderNumbers.get(intent.getOrderId()), intent.getFailureCode(),
                intent.getCreatedByName(), refs.get(intent.getCompanyId()))).toList();
    }

    private static String displayStatus(DistributorPaymentIntent intent) {
        return switch (intent.getStatus()) {
            case "succeeded" -> "succeeded";
            case "canceled" -> "canceled";
            case "requires_payment_method" -> intent.getFailureCode() != null ? "failed" : "pending";
            default -> "pending";
        };
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
