package com.buyology.ecommerce.distributor.common;

import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The distributor programme's emails, in the Dithari branding of EmailService. Bodies are plain text
 * (EmailService escapes them), and every send waits for the transaction that caused it to commit.
 */
@Component
public class DistributorMailer {

    private final EmailService emailService;
    private final DistributorMemberRepository members;
    private final DistributorProperties props;

    public DistributorMailer(EmailService emailService, DistributorMemberRepository members, DistributorProperties props) {
        this.emailService = emailService;
        this.members = members;
        this.props = props;
    }

    /** Active members of a company holding any of these roles. */
    public Set<String> team(UUID companyId, DistributorMember.Role... roles) {
        List<DistributorMember.Role> wanted = roles.length == 0 ? Arrays.asList(DistributorMember.Role.values()) : Arrays.asList(roles);
        Set<String> out = new LinkedHashSet<>();
        members.findByCompanyIdAndStatusAndRoleIn(companyId, DistributorMember.Status.ACTIVE, wanted)
                .forEach(member -> out.add(member.getEmail()));
        return out;
    }

    /** One member's email, if they belong to the company. */
    public String memberEmail(UUID memberId, UUID companyId) {
        if (memberId == null) return null;
        return members.findByIdAndCompanyId(memberId, companyId).map(DistributorMember::getEmail).orElse(null);
    }

    public Set<String> staff() {
        return new LinkedHashSet<>(props.getNotifyEmails());
    }

    public void invite(String email, String name, String companyName, String role, String link, int validHours) {
        String text = paragraphs(
                "Hi " + orDefault(name, "there") + ",",
                "You have been invited to the Dithari distributor dashboard for " + nz(companyName) + " as " + nz(role) + ".",
                "The link works once and expires in " + validHours + " hours. You will then set up two-factor sign-in "
                        + "with Google Authenticator.");
        send(Set.of(email), "Your Dithari distributor account", "You're invited", text, "Set your password", link);
    }

    public void orderPlaced(Collection<String> to, String orderNumber, String status, BigDecimal total, String currency,
                            String paymentMethod) {
        String text = paragraphs(
                "Your order " + nz(orderNumber) + " was received.",
                "Total: " + money(total, currency) + "\nPayment: " + nz(paymentMethod).replace('_', ' '),
                "awaiting_payment".equals(status) ? "It will be released for processing as soon as the payment is confirmed." : null);
        send(to, "Dithari order " + orderNumber + " received", "Order received", text, "View your orders", link("/orders"));
    }

    /** The same news for Dithari staff, who work in the admin dashboard. */
    public void staffOrderPlaced(String companyName, String orderNumber, String status, BigDecimal total, String currency,
                                 String paymentMethod) {
        String text = paragraphs(
                nz(companyName) + " placed distributor order " + nz(orderNumber) + ".",
                "Total: " + money(total, currency) + "\nPayment: " + nz(paymentMethod).replace('_', ' '),
                "awaiting_payment".equals(status) ? "It is waiting for payment." : "Process it in the admin dashboard under Distributors → Orders.");
        send(staff(), "Distributor order " + orderNumber + " received", "New distributor order", text, null, null);
    }

    public void orderPaid(Collection<String> to, String orderNumber) {
        String text = "Payment for order " + nz(orderNumber) + " is confirmed and the order is now placed.";
        send(to, "Dithari order " + orderNumber + " is placed", "Payment confirmed", text, "View the order", link("/orders"));
    }

    public void approvalRequested(Collection<String> to, String requestNumber, String requesterName, BigDecimal total,
                                  String currency) {
        String text = paragraphs(
                orDefault(requesterName, "A buyer") + " placed an order above their approval limit.",
                "Request: " + nz(requestNumber) + "\nTotal: " + money(total, currency));
        send(to, "Approval needed: " + requestNumber, "Approval requested", text, "Review the request", link("/approvals"));
    }

    public void approvalDecided(Collection<String> to, String requestNumber, boolean approved, String orderNumber,
                                String reason) {
        String text = approved
                ? "Your request " + nz(requestNumber) + " was approved and placed as order " + nz(orderNumber) + "."
                : "Your request " + nz(requestNumber) + " was not approved" + (isBlank(reason) ? "." : ": " + reason);
        send(to, "Approval " + (approved ? "granted" : "declined") + ": " + requestNumber,
                approved ? "Request approved" : "Request declined", text, "Open approvals", link("/approvals"));
    }

    public void bankTransferReceived(Collection<String> companyTo, String companyName, String transferNumber,
                                     BigDecimal amount, String currency) {
        String text = "We received your bank transfer notice " + nz(transferNumber) + " for " + money(amount, currency)
                + ". Dithari finance will check it against our account and confirm.";
        send(companyTo, "Bank transfer " + transferNumber + " received", "Transfer received", text, "Open payments",
                link("/payments"));
        String staffText = paragraphs(
                nz(companyName) + " submitted bank transfer " + nz(transferNumber) + " for " + money(amount, currency)
                        + " with proof of payment.",
                "Review it in the admin dashboard under Distributors → Payments.");
        send(staff(), "Distributor bank transfer to review: " + transferNumber, "Bank transfer to review", staffText, null, null);
    }

    public void bankTransferApproved(Collection<String> to, String transferNumber, BigDecimal received, String currency,
                                     String receiptNumber) {
        String text = "Your bank transfer " + nz(transferNumber) + " is confirmed: we received " + money(received, currency)
                + ". Receipt " + nz(receiptNumber) + ".";
        send(to, "Bank transfer " + transferNumber + " confirmed", "Transfer confirmed", text, "View your invoices",
                link("/invoices"));
    }

    public void bankTransferRejected(Collection<String> to, String transferNumber, String reason, String note) {
        String text = paragraphs(
                "We could not confirm your bank transfer " + nz(transferNumber) + " (" + nz(reason).replace('_', ' ') + ")"
                        + (isBlank(note) ? "." : ": " + note),
                "You can submit it again with a new proof from the dashboard.");
        send(to, "Action needed: bank transfer " + transferNumber, "Transfer not confirmed", text, "Open payments",
                link("/payments"));
    }

    public void orderShipped(Collection<String> to, String orderNumber, String carrier, String tracking) {
        String text = paragraphs(
                "Your order " + nz(orderNumber) + " has shipped.",
                "Carrier: " + nz(carrier) + "\nTracking: " + nz(tracking));
        send(to, "Dithari order " + orderNumber + " shipped", "Order shipped", text, "Track the order", link("/orders"));
    }

    public void orderDelivered(Collection<String> to, String orderNumber) {
        String text = "Your order " + nz(orderNumber) + " was delivered. Its units are now in your regional store; set "
                + "their retail prices and switch them on under My store.";
        send(to, "Dithari order " + orderNumber + " delivered", "Order delivered", text, "Open My store", link("/my-store"));
    }

    public void orderCancelled(Collection<String> to, String orderNumber, String reason) {
        String text = "Order " + nz(orderNumber) + " was cancelled" + (isBlank(reason) ? "." : ": " + reason);
        send(to, "Dithari order " + orderNumber + " cancelled", "Order cancelled", text, "View your orders", link("/orders"));
    }

    /** Text goes out as plain text: EmailService escapes it and every other field but the subject. */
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
        return Arrays.stream(parts).filter(part -> !isBlank(part)).collect(Collectors.joining("\n\n"));
    }

    private static String money(BigDecimal amount, String currency) {
        return (currency == null ? "" : currency + " ") + Money.of(amount).toPlainString();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String orDefault(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
