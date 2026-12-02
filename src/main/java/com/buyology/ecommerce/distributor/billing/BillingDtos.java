package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CardView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.TotalsView;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of invoices, statements and credit, after the dashboard's {@code src/lib/invoices/types.ts}. */
public final class BillingDtos {

    private BillingDtos() {
    }

    public record BillToView(String companyName, String taxId, AddressView address) {}

    public record InvoiceLineView(String sku, String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InvoicePaymentView(UUID id, Instant at, BigDecimal amount, String method, String reference,
                                     CardView card, String transferId) {}

    public record InvoiceView(
            String id,
            UUID uuid,
            String orderId,
            Instant issuedAt,
            Instant dueAt,
            String paymentMethod,
            String currency,
            BillToView billTo,
            List<InvoiceLineView> lines,
            TotalsView totals,
            List<InvoicePaymentView> payments,
            String status,
            BigDecimal amountPaid,
            BigDecimal balance) {}

    public record AdminInvoiceView(@JsonUnwrapped InvoiceView invoice, CompanyRef company) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StatementEntryView(Instant date, String type, String reference, String relatedTo, String method,
                                     BigDecimal debit, BigDecimal credit, BigDecimal balance) {}

    public record AgingView(BigDecimal current, BigDecimal days1to30, BigDecimal days31to60, BigDecimal days60plus) {}

    public record StatementView(String from, String to, BigDecimal openingBalance, List<StatementEntryView> entries,
                                BigDecimal closingBalance, AgingView aging, BigDecimal totalDue,
                                BigDecimal availableCredit) {}

    public record CreditSummaryView(int termDays, BigDecimal limit, BigDecimal used, BigDecimal available,
                                    BigDecimal utilisation, List<InvoiceView> openInvoices,
                                    List<InvoiceView> overdueInvoices, long maxDaysOverdue) {}
}
