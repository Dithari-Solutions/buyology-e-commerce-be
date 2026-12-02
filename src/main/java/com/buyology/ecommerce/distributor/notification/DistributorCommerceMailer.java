package com.buyology.ecommerce.distributor.notification;

import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.distributor.common.AfterCommit;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The emails of distributor commerce (allocations, quotes, returns, credit notes, payment reminders, store
 * orders, profile changes), in the Dithari layout of EmailService like DistributorMailer's. Bodies are plain
 * text (EmailService escapes them), and every send waits for the transaction that caused it to commit.
 */
@Component
public class DistributorCommerceMailer {

    private final EmailService emailService;
    private final DistributorProperties props;

    public DistributorCommerceMailer(EmailService emailService, DistributorProperties props) {
        this.emailService = emailService;
        this.props = props;
    }

    public Set<String> staff() {
        return new LinkedHashSet<>(props.getNotifyEmails());
    }

    public void allocationCreated(Collection<String> to, String allocationNumber, String itemName, int units,
                                  String reservedUntil) {
        String text = paragraphs(
                "Dithari reserved " + units + " unit(s) of " + nz(itemName) + " for you at an agreed price ("
                        + nz(allocationNumber) + ").",
                "Order them from Allocations before the end of " + nz(reservedUntil) + " (Dubai time); after that the "
                        + "remaining units go back to Dithari's stock.");
        send(to, "Stock reserved for you: " + allocationNumber, "Stock reserved", text, "Open allocations", link("/allocations"));
    }

    public void quoteUpdated(Collection<String> to, String quoteNumber, String status, String detail) {
        String text = paragraphs(
                switch (status) {
                    case "offered" -> "Dithari sent an offer for your quote request " + nz(quoteNumber) + ".";
                    case "declined" -> "Dithari declined your quote request " + nz(quoteNumber) + ".";
                    default -> "There is a new message on your quote " + nz(quoteNumber) + ".";
                },
                detail);
        send(to, "Quote " + quoteNumber + ": " + status.replace('_', ' '), "Quote update", text, "Open the quote",
                link("/quotes"));
    }

    /** Dithari's B2B desk: a distributor asked for, countered, accepted or declined a quote, or wrote on it. */
    public void staffQuote(String companyName, String quoteNumber, String what) {
        String text = paragraphs(nz(companyName) + " " + what + " (quote " + nz(quoteNumber) + ").",
                "Answer it in the admin dashboard under Distributors → Quotes.");
        send(staff(), "Distributor quote " + quoteNumber, "Distributor quote", text, null, null);
    }

    public void returnUpdated(Collection<String> to, String rmaNumber, String status, String detail) {
        String text = paragraphs("Your return " + nz(rmaNumber) + " is now " + status.replace('_', ' ') + ".", detail);
        send(to, "Return " + rmaNumber + ": " + status.replace('_', ' '), "Return update", text, "Open returns",
                link("/returns"));
    }

    public void staffReturnOpened(String companyName, String rmaNumber, String orderNumber, int quantity, String reason) {
        String text = paragraphs(nz(companyName) + " opened return " + nz(rmaNumber) + " for " + quantity
                        + " unit(s) of order " + nz(orderNumber) + " (" + nz(reason).replace('_', ' ') + ").",
                "Review it in the admin dashboard under Distributors → Returns.");
        send(staff(), "Distributor return to review: " + rmaNumber, "Return to review", text, null, null);
    }

    public void creditNoteIssued(Collection<String> to, String creditNoteNumber, BigDecimal amount, String currency,
                                 String why, BigDecimal remaining) {
        String text = paragraphs(
                "Dithari issued credit note " + nz(creditNoteNumber) + " for " + money(amount, currency) + " (" + nz(why) + ").",
                Money.positive(remaining)
                        ? money(remaining, currency) + " of it is available as account credit; apply it to an invoice under Invoices."
                        : "It was applied to your open invoices.");
        send(to, "Credit note " + creditNoteNumber, "Credit note issued", text, "View your invoices", link("/invoices"));
    }

    public void paymentReminder(Collection<String> to, String orderNumber, String invoiceNumber, BigDecimal balance,
                                String currency, String cancelOn) {
        String text = paragraphs(
                "We have not received the bank transfer for order " + nz(orderNumber) + " (invoice " + nz(invoiceNumber)
                        + ", " + money(balance, currency) + " due).",
                "Unless it is paid or a transfer proof is submitted, the order is cancelled automatically on "
                        + nz(cancelOn) + " and its stock is released.");
        send(to, "Payment reminder: order " + orderNumber, "Payment reminder", text, "Pay the invoice", link("/invoices"));
    }

    public void storeOrderReceived(Collection<String> to, String orderNumber, int units, boolean cash) {
        String text = paragraphs(
                "A customer ordered " + units + " unit(s) from your store on the regional Dithari storefront (order "
                        + nz(orderNumber) + ").",
                cash ? "It is cash on delivery: collect the amount from the customer on delivery." : "It is paid.",
                "Pack it and record the carrier and tracking number under My store → Store orders.");
        send(to, "New store order " + orderNumber, "New store order", text, "Open store orders", link("/my-store/orders"));
    }

    public void staffProfileChanged(String companyName, Collection<String> fields) {
        String text = paragraphs(nz(companyName) + " changed its company profile: " + String.join(", ", fields) + ".",
                "The details are in the admin dashboard under Distributors.");
        send(staff(), "Distributor profile changed: " + companyName, "Profile changed", text, null, null);
    }

    private void send(Collection<String> recipients, String subject, String heading, String text, String actionLabel,
                      String actionUrl) {
        Set<String> to = new LinkedHashSet<>();
        if (recipients != null) recipients.stream().filter(e -> e != null && !e.isBlank()).forEach(to::add);
        if (to.isEmpty()) return;
        AfterCommit.run(() -> to.forEach(address ->
                emailService.sendDistributorEmail(address, subject, heading, text, actionLabel, actionUrl)));
    }

    private String link(String path) {
        return props.getDashboardBaseUrl() + path;
    }

    private static String paragraphs(String... parts) {
        return Arrays.stream(parts).filter(part -> part != null && !part.isBlank()).collect(Collectors.joining("\n\n"));
    }

    private static String money(BigDecimal amount, String currency) {
        return (currency == null ? "" : currency + " ") + Money.of(amount).toPlainString();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}
