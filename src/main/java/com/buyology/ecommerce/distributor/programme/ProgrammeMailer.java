package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.distributor.common.AfterCommit;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The programme's emails, in the Dithari layout of {@link EmailService#sendDistributorEmail}: plain text bodies
 * (escaped there), a button to the dashboard page concerned, and nothing sent until the change commits.
 *
 * <p>Subjects are not escaped by EmailService, and some carry text a person typed (a lead's company, a ticket's
 * subject), so every value put in a subject goes through {@link #inline} first: no line breaks or control
 * characters, at most 80 characters.
 *
 * <p>Emails to the distributor's team follow each member's email preferences for the event (the dashboard's
 * notification settings, {@link DistributorNotifier#keepingEmail}); the in-app entry always arrives. Emails to
 * Dithari staff and the reseller invite are not preference-controlled.
 */
@Component
public class ProgrammeMailer {

    private static final Role[] NETWORK = {Role.OWNER, Role.BUYER};
    private static final Role[] SELL_OUT = {Role.OWNER, Role.BUYER, Role.LOGISTICS};

    private final EmailService emailService;
    private final DistributorMailer team;
    private final DistributorProperties distributorProps;
    private final ProgrammeProperties props;
    private final DistributorNotifier notifier;

    public ProgrammeMailer(EmailService emailService, DistributorMailer team, DistributorProperties distributorProps,
                           ProgrammeProperties props, DistributorNotifier notifier) {
        this.emailService = emailService;
        this.team = team;
        this.distributorProps = distributorProps;
        this.props = props;
        this.notifier = notifier;
    }

    // ── resellers ────────────────────────────────────────────────────────────────

    /** To the reseller's contact. Resellers do not sign in yet, so there is no link: the distributor follows up. */
    public void resellerInvite(String email, String contactName, String distributorName, String managerName,
                               String managerEmail, String managerPhone) {
        String text = paragraphs(
                "Hi " + orDefault(contactName, "there") + ",",
                nz(distributorName) + " has invited your company to join its reseller network for Dithari products.",
                "Your account manager will contact you to complete the set-up"
                        + (isBlank(managerName) ? "." : ": " + managerName
                        + (isBlank(managerEmail) ? "" : "\n" + managerEmail)
                        + (isBlank(managerPhone) ? "" : "\n" + managerPhone)),
                "If you did not expect this email, you can ignore it.");
        send(Set.of(email), "Invitation to the " + inline(distributorName) + " reseller network", "You're invited", text,
                null, null);
    }

    // ── leads ────────────────────────────────────────────────────────────────────

    public void leadAssigned(UUID companyId, String number, String leadCompany, int hours) {
        String text = paragraphs("Dithari passed on a new lead: " + nz(leadCompany) + " (" + nz(number) + ").",
                "Accept or decline it within " + hours + " hours.");
        send(keeping(companyId, "lead_assigned", team.team(companyId, NETWORK)), "New lead: " + inline(leadCompany), "New lead", text, "Open the lead",
                link("/leads/" + number));
    }

    public void leadDueSoon(UUID companyId, String number, String leadCompany, long hoursLeft) {
        String text = "Respond to the lead from " + nz(leadCompany) + " (" + nz(number) + "): " + hoursLeft
                + (hoursLeft == 1 ? " hour" : " hours") + " left to accept or decline it.";
        send(keeping(companyId, "lead_due_soon", team.team(companyId, NETWORK)), "Respond to " + inline(leadCompany) + " soon", "Lead response due soon", text,
                "Open the lead", link("/leads/" + number));
    }

    public void leadOverdue(UUID companyId, String companyName, String number, String leadCompany) {
        String text = "The response deadline for the lead from " + nz(leadCompany) + " (" + nz(number)
                + ") has passed. Accept or decline the lead now.";
        send(keeping(companyId, "lead_overdue", team.team(companyId, NETWORK)), "Lead response overdue: " + inline(leadCompany), "Lead response overdue", text,
                "Open the lead", link("/leads/" + number));
        String staffText = paragraphs(nz(companyName) + " has not answered lead " + nz(number) + " (" + nz(leadCompany)
                + ") by its deadline.", "Reassign it in the admin dashboard under Distributors → Leads if needed.");
        send(team.staff(), "Lead " + inline(number) + " not answered by " + inline(companyName), "Lead overdue", staffText,
                null, null);
    }

    public void staffLeadDeclined(String companyName, String number, String leadCompany, String reason) {
        String text = paragraphs(nz(companyName) + " declined lead " + nz(number) + " (" + nz(leadCompany) + "): "
                + nz(reason).replace('_', ' ') + ".", "Reassign it in the admin dashboard under Distributors → Leads.");
        send(team.staff(), "Lead " + inline(number) + " declined by " + inline(companyName), "Lead declined", text, null, null);
    }

    // ── sell-out ─────────────────────────────────────────────────────────────────

    public void sellOutDue(UUID companyId, String period, String periodLabel, String dueDate) {
        String text = "Your " + periodLabel + " sell-out report is due " + dueDate
                + ". Submit your sales and month-end stock by then.";
        send(keeping(companyId, "sell_out_due", team.team(companyId, SELL_OUT)), periodLabel + " sell-out report due " + dueDate, "Sell-out report due", text,
                "Open the report", link("/sell-out/" + period));
    }

    public void sellOutOverdue(UUID companyId, String period, String periodLabel, String dueDate) {
        String text = "Your " + periodLabel + " sell-out report was due " + dueDate + ". Submit it as soon as you can.";
        send(keeping(companyId, "sell_out_overdue", team.team(companyId, SELL_OUT)), periodLabel + " sell-out report overdue", "Sell-out report overdue", text,
                "Open the report", link("/sell-out/" + period));
    }

    public void sellOutAccepted(UUID companyId, String period, String periodLabel) {
        send(keeping(companyId, "sell_out_accepted", team.team(companyId, SELL_OUT)), periodLabel + " sell-out report accepted", "Report accepted",
                "Dithari accepted your " + periodLabel + " sell-out report.", "Open the report", link("/sell-out/" + period));
    }

    public void sellOutCorrection(UUID companyId, String period, String periodLabel, String comment, String dueDate) {
        String text = paragraphs("Dithari asked for a correction to your " + periodLabel + " sell-out report:",
                nz(comment), "Please correct it and submit it again by " + dueDate + ".");
        send(keeping(companyId, "sell_out_correction", team.team(companyId, SELL_OUT)), periodLabel + " sell-out report needs a correction", "Correction requested",
                text, "Open the report", link("/sell-out/" + period));
    }

    public void staffSellOutSubmitted(String companyName, String periodLabel, boolean resubmission) {
        String text = paragraphs(nz(companyName) + (resubmission ? " resubmitted" : " submitted") + " its " + periodLabel
                + " sell-out report.", "Review it in the admin dashboard under Distributors → Sell-out.");
        send(team.staff(), "Sell-out report to review: " + inline(companyName) + ", " + periodLabel, "Sell-out report to review",
                text, null, null);
    }

    // ── targets and MDF ──────────────────────────────────────────────────────────

    public void rebateSettled(UUID companyId, int quarter, int year, BigDecimal amount, String currency, String creditNote) {
        String text = "Your rebate for Q" + quarter + " " + year + " was paid: " + money(amount, currency)
                + " was credited to your account as credit note " + nz(creditNote) + ".";
        send(keeping(companyId, "rebate_settled", team.team(companyId, Role.OWNER, Role.FINANCE)), "Rebate for Q" + quarter + " " + year + " paid", "Rebate paid",
                text, "Open targets", link("/targets"));
    }

    public void staffMdfSubmitted(String companyName, String number, String title, BigDecimal amount, String currency,
                                  boolean claim) {
        String text = paragraphs(nz(companyName) + (claim ? " claimed " : " asks for pre-approval of ") + money(amount, currency)
                        + " of marketing funds: " + nz(title) + " (" + nz(number) + ").",
                "Review it in the admin dashboard under Distributors → Marketing funds.");
        send(team.staff(), (claim ? "MDF claim to review: " : "MDF request to review: ") + inline(number),
                claim ? "MDF claim to review" : "MDF request to review", text, null, null);
    }

    public void mdfDecided(UUID companyId, UUID creatorMemberId, String number, String title, String status, String note,
                           BigDecimal amount, String currency, String creditNote) {
        String text = switch (status) {
            case "pre_approved" -> "Your marketing fund request " + nz(title) + " (" + nz(number) + ") was pre-approved"
                    + (amount == null ? "." : " for " + money(amount, currency) + ".")
                    + " After the activity, claim it with your proof.";
            case "declined" -> "Your marketing fund request " + nz(title) + " (" + nz(number) + ") was declined.";
            case "claim_approved" -> "Your marketing fund claim for " + nz(title) + " (" + nz(number) + ") was approved: "
                    + money(amount, currency) + " was credited to your account as credit note " + nz(creditNote) + ".";
            default -> "Your marketing fund claim for " + nz(title) + " (" + nz(number) + ") was rejected.";
        };
        String body = paragraphs(text, isBlank(note) ? null : "Dithari: " + note);
        Set<String> to = new LinkedHashSet<>(team.team(companyId, NETWORK));
        String creator = team.memberEmail(creatorMemberId, companyId);
        if (creator != null) to.add(creator);
        String heading = switch (status) {
            case "pre_approved" -> "MDF request pre-approved";
            case "declined" -> "MDF request declined";
            case "claim_approved" -> "MDF claim paid";
            default -> "MDF claim rejected";
        };
        String event = status.startsWith("claim_") ? "mdf_claim_decided" : "mdf_request_decided";
        send(keeping(companyId, event, to), heading + ": " + inline(number), heading, body, "Open the request",
                link("/mdf/" + number));
    }

    // ── documents ────────────────────────────────────────────────────────────────

    public void staffDocumentUploaded(String companyName, String kindLabel) {
        String text = paragraphs(nz(companyName) + " uploaded its " + kindLabel + " for review.",
                "Review it in the admin dashboard under Distributors → Documents.");
        send(team.staff(), "Document to review: " + inline(companyName) + ", " + kindLabel, "Document to review", text, null, null);
    }

    public void documentReviewed(UUID companyId, String kindLabel, boolean approved, String reason) {
        String text = approved ? "Dithari approved your " + kindLabel + "."
                : paragraphs("Dithari could not accept your " + kindLabel + ".", isBlank(reason) ? null : "Reason: " + reason,
                "Please upload a new copy.");
        send(keeping(companyId, "document_reviewed", team.team(companyId, Role.OWNER)), kindLabel + (approved ? " approved" : " needs a new upload"),
                approved ? "Document approved" : "Document rejected", text, "Open documents", link("/documents"));
    }

    public void documentExpiry(UUID companyId, String companyName, String kindLabel, boolean expired, long days,
                               String expiresOn) {
        String text = expired
                ? "Your " + kindLabel + " expired on " + expiresOn + ". Upload a valid copy to keep your account in good standing."
                : "Your " + kindLabel + " expires on " + expiresOn + " (in " + days + (days == 1 ? " day" : " days")
                + "). Upload the renewed copy before then.";
        send(keeping(companyId, "document_expiry", team.team(companyId, Role.OWNER)), kindLabel + (expired ? " expired" : " expires soon"),
                expired ? "Document expired" : "Document expiring", text, "Open documents", link("/documents"));
        if (expired) {
            send(team.staff(), "Expired document: " + inline(companyName) + ", " + kindLabel, "Distributor document expired",
                    nz(companyName) + "'s " + kindLabel + " expired on " + expiresOn + ".", null, null);
        }
    }

    // ── support ──────────────────────────────────────────────────────────────────

    public void staffTicket(String companyName, String number, String subject, String priority, boolean reply,
                            String assigneeEmail) {
        String text = paragraphs(nz(companyName) + (reply ? " replied on ticket " : " opened ticket ") + nz(number) + ": "
                + nz(subject) + " (priority " + nz(priority) + ").", "Answer it in the admin dashboard under Distributors → Support.");
        Set<String> to = new LinkedHashSet<>(supportStaff());
        if (assigneeEmail != null && !assigneeEmail.isBlank()) to.add(assigneeEmail);
        send(to, (reply ? "Reply on " : "New ticket ") + inline(number) + ": " + inline(subject),
                reply ? "Distributor replied" : "New support ticket", text, null, null);
    }

    public void staffTicketOverdue(String companyName, String number, String subject, String priority, int hours) {
        String text = "Ticket " + nz(number) + " from " + nz(companyName) + " (" + nz(subject) + ", priority " + nz(priority)
                + ") has waited longer than its " + hours + "-hour response target.";
        send(supportStaff(), "Response overdue: " + inline(number), "Support response overdue", text, null, null);
    }

    public void ticketUpdated(UUID companyId, UUID creatorMemberId, String number, String subject, String status) {
        String text = "waiting_on_you".equals(status)
                ? "Dithari replied on your ticket " + nz(number) + " (" + nz(subject) + ")."
                : "Dithari resolved your ticket " + nz(number) + " (" + nz(subject) + "). You can reopen it within "
                + props.getSupportReopenDays() + " days if something is still wrong.";
        Set<String> to = new LinkedHashSet<>(team.team(companyId, Role.OWNER));
        String creator = team.memberEmail(creatorMemberId, companyId);
        if (creator != null) to.add(creator);
        send(keeping(companyId, "support_updated", to), "Ticket " + inline(number) + ": " + ("waiting_on_you".equals(status) ? "Dithari replied" : "resolved"),
                "waiting_on_you".equals(status) ? "Dithari replied" : "Ticket resolved", text, "Open the ticket",
                link("/support/" + number));
    }

    // ── plumbing ─────────────────────────────────────────────────────────────────

    /** The team's addresses for {@code event}, minus the members who turned that event's email off. */
    private Set<String> keeping(UUID companyId, String event, Collection<String> addresses) {
        return notifier.keepingEmail(companyId, event, addresses);
    }

    private Set<String> supportStaff() {
        Set<String> out = new LinkedHashSet<>();
        props.getSupportNotifyEmails().stream().filter(e -> e != null && !e.isBlank()).map(String::trim).forEach(out::add);
        return out.isEmpty() ? team.staff() : out;
    }

    private void send(Collection<String> recipients, String subject, String heading, String text, String actionLabel,
                      String actionUrl) {
        Set<String> to = new LinkedHashSet<>();
        if (recipients != null) recipients.stream().filter(e -> e != null && !e.isBlank()).forEach(to::add);
        if (to.isEmpty()) return;
        String safeSubject = inline(subject, 150);
        AfterCommit.run(() -> to.forEach(address ->
                emailService.sendDistributorEmail(address, safeSubject, heading, text, actionLabel, actionUrl)));
    }

    private String link(String path) {
        return distributorProps.getDashboardBaseUrl() + path;
    }

    /** A value made safe for an email subject: one line, no control characters, at most 80 characters. */
    static String inline(String value) {
        return inline(value, 80);
    }

    static String inline(String value, int max) {
        if (value == null) return "";
        String one = value.replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").replaceAll("\\s{2,}", " ").trim();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    private static String paragraphs(String... parts) {
        return Arrays.stream(parts).filter(part -> !isBlank(part)).collect(Collectors.joining("\n\n"));
    }

    static String money(BigDecimal amount, String currency) {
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
