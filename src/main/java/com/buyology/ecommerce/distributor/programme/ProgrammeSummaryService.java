package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.FullView;
import com.buyology.ecommerce.distributor.agreement.AgreementService;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.DocumentView;
import com.buyology.ecommerce.distributor.compliance.ComplianceService;
import com.buyology.ecommerce.distributor.lead.LeadDtos.LeadCounts;
import com.buyology.ecommerce.distributor.lead.LeadService;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.BalanceView;
import com.buyology.ecommerce.distributor.mdf.MdfService;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerCounts;
import com.buyology.ecommerce.distributor.reseller.ResellerService;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.SellOutSummary;
import com.buyology.ecommerce.distributor.sellout.SellOutService;
import com.buyology.ecommerce.distributor.support.SupportDtos.SupportCounts;
import com.buyology.ecommerce.distributor.support.SupportService;
import com.buyology.ecommerce.distributor.target.TargetDtos.CurrentQuarterView;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetsOverview;
import com.buyology.ecommerce.distributor.target.TargetService;
import com.buyology.ecommerce.distributor.common.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * The overview dashboard's programme and network cards (the dashboard's {@code programme/index.ts} and
 * {@code resellers/summary.ts}). Each section is filled only when the caller's role may open that area; otherwise
 * it is null (or 0 for the rebate awaiting payment), so the summary never shows more than the pages would.
 */
@Service
public class ProgrammeSummaryService {

    public record TargetSummary(String quarterId, int quarter, int year, BigDecimal target, BigDecimal purchases,
                                BigDecimal achievementPercent, BigDecimal projectedPercent, BigDecimal projectedRatePercent,
                                BigDecimal projectedRebate, BigDecimal neededForNextTier, BigDecimal nextTierFromPercent,
                                int daysLeft) {}

    public record MdfSummary(int year, BigDecimal available, BigDecimal accrued, BigDecimal committed, LocalDate expiresOn,
                             long daysToExpiry) {}

    public record DocumentSummary(List<String> expired, List<String> expiring, List<String> actionNeeded, long underReview) {}

    public record AgreementSummary(String number, LocalDate endDate, LocalDate noticeDeadline, long daysToRenewalNotice) {}

    public record ProgrammeSummary(TargetSummary target, BigDecimal rebateAwaitingPayment, MdfSummary mdf,
                                   DocumentSummary documents, SupportCounts support, AgreementSummary agreement) {}

    public record NetworkSummary(ResellerCounts resellers, LeadCounts leads, SellOutSummary sellOut) {}

    private final TargetService targets;
    private final MdfService mdf;
    private final ComplianceService compliance;
    private final SupportService support;
    private final AgreementService agreements;
    private final ResellerService resellers;
    private final LeadService leads;
    private final SellOutService sellOut;

    public ProgrammeSummaryService(TargetService targets, MdfService mdf, ComplianceService compliance, SupportService support,
                                   AgreementService agreements, ResellerService resellers, LeadService leads,
                                   SellOutService sellOut) {
        this.targets = targets;
        this.mdf = mdf;
        this.compliance = compliance;
        this.support = support;
        this.agreements = agreements;
        this.resellers = resellers;
        this.leads = leads;
        this.sellOut = sellOut;
    }

    @Transactional(readOnly = true)
    public ProgrammeSummary programme(DistributorPrincipal me) {
        TargetSummary target = null;
        BigDecimal awaiting = Money.ZERO;
        if (me.can(DistributorAction.TARGETS_VIEW)) {
            TargetsOverview overview = targets.overview(me.companyId());
            CurrentQuarterView c = overview.current();
            if (c != null) {
                target = new TargetSummary(c.quarter().id(), c.quarter().number(), c.quarter().year(), c.target(), c.purchases(),
                        c.achievementPercent(), c.projectedPercent(),
                        c.projectedTier() == null ? BigDecimal.ZERO : c.projectedTier().ratePercent(), c.projectedRebate(),
                        c.neededForNextTier(), c.nextTier() == null ? null : c.nextTier().fromPercent(), c.daysLeft());
            }
            awaiting = overview.past().stream().filter(p -> "pending".equals(p.status())).map(p -> p.rebate())
                    .reduce(Money.ZERO, BigDecimal::add);
        }
        MdfSummary fund = null;
        if (me.can(DistributorAction.MDF_MANAGE)) {
            BalanceView b = mdf.balance(me.companyId());
            fund = new MdfSummary(b.year(), b.available(), b.accrued(), b.committed(), b.expiresOn(), b.daysToExpiry());
        }
        DocumentSummary documents = null;
        if (me.can(DistributorAction.DOCUMENTS_MANAGE)) {
            List<DocumentView> docs = compliance.list(me.companyId());
            documents = new DocumentSummary(kinds(docs, "expired"), kinds(docs, "expiring"), kinds(docs, "missing", "rejected"),
                    docs.stream().filter(d -> "under_review".equals(d.state())).count());
        }
        AgreementSummary agreement = null;
        if (me.can(DistributorAction.AGREEMENT_VIEW)) {
            FullView view = agreements.view(me.companyId());
            if (view != null) {
                agreement = new AgreementSummary(view.agreement().number(), view.agreement().endDate(), view.renewal().noticeDeadline(),
                        view.renewal().daysToNotice());
            }
        }
        SupportCounts tickets = me.can(DistributorAction.SUPPORT_USE) ? support.counts(me.companyId()) : new SupportCounts(0, 0, 0);
        return new ProgrammeSummary(target, awaiting, fund, documents, tickets, agreement);
    }

    @Transactional(readOnly = true)
    public NetworkSummary network(DistributorPrincipal me) {
        return new NetworkSummary(
                me.can(DistributorAction.RESELLERS_VIEW) ? resellers.counts(me.companyId()) : null,
                me.can(DistributorAction.LEADS_MANAGE) ? leads.counts(me.companyId()) : null,
                me.can(DistributorAction.SELL_OUT_SUBMIT) ? sellOut.summary(me.companyId()) : null);
    }

    private static List<String> kinds(List<DocumentView> docs, String... states) {
        Set<String> wanted = Set.of(states);
        return docs.stream().filter(d -> wanted.contains(d.state())).map(DocumentView::kind).toList();
    }
}
