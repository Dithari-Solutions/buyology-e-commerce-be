package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar.Quarter;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeJson;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties.RebateTier;
import com.buyology.ecommerce.distributor.programme.ProgrammePurchases;
import com.buyology.ecommerce.distributor.programme.ProgrammePurchases.Totals;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.credit.ProgrammeCreditNotes;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.target.TargetDtos.AdminRebateView;
import com.buyology.ecommerce.distributor.target.TargetDtos.AdminTargets;
import com.buyology.ecommerce.distributor.target.TargetDtos.CategoryProgressView;
import com.buyology.ecommerce.distributor.target.TargetDtos.ClosingInput;
import com.buyology.ecommerce.distributor.target.TargetDtos.ClosingView;
import com.buyology.ecommerce.distributor.target.TargetDtos.CurrentQuarterView;
import com.buyology.ecommerce.distributor.target.TargetDtos.PastQuarterView;
import com.buyology.ecommerce.distributor.target.TargetDtos.QuarterTargetView;
import com.buyology.ecommerce.distributor.target.TargetDtos.QuarterView;
import com.buyology.ecommerce.distributor.target.TargetDtos.RebatePayoutView;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetInput;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetsOverview;
import com.buyology.ecommerce.distributor.target.TargetDtos.TierView;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Quarterly purchase targets and rebates (the dashboard's {@code targets/index.ts}). Progress is counted from the
 * distributor's orders ({@link ProgrammePurchases}); Dithari sets the targets and settles a closed quarter's rebate
 * as a credit note.
 */
@Service
public class TargetService {

    private static final BigDecimal MAX_TARGET = new BigDecimal("1000000000");

    private final QuarterTargetRepository targets;
    private final RebatePayoutRepository payouts;
    private final ProgrammePurchases purchases;
    private final ProgrammeCreditNotes creditNotes;
    private final ProgrammeCompanies companies;
    private final DistributorCatalogItemRepository catalog;
    private final ProgrammeProperties props;
    private final DistributorProperties distributorProps;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final Clock clock;

    @Autowired
    public TargetService(QuarterTargetRepository targets, RebatePayoutRepository payouts, ProgrammePurchases purchases,
                         ProgrammeCreditNotes creditNotes, ProgrammeCompanies companies, DistributorCatalogItemRepository catalog,
                         ProgrammeProperties props, DistributorProperties distributorProps, ProgrammeMailer mailer,
                         ProgrammeNotices notices, DistributorAudit audit, StaffCaller staff) {
        this(targets, payouts, purchases, creditNotes, companies, catalog, props, distributorProps, mailer, notices, audit, staff,
                Clock.systemUTC());
    }

    TargetService(QuarterTargetRepository targets, RebatePayoutRepository payouts, ProgrammePurchases purchases,
                  ProgrammeCreditNotes creditNotes, ProgrammeCompanies companies, DistributorCatalogItemRepository catalog,
                  ProgrammeProperties props, DistributorProperties distributorProps, ProgrammeMailer mailer,
                  ProgrammeNotices notices, DistributorAudit audit, StaffCaller staff, Clock clock) {
        this.targets = targets;
        this.payouts = payouts;
        this.purchases = purchases;
        this.creditNotes = creditNotes;
        this.companies = companies;
        this.catalog = catalog;
        this.props = props;
        this.distributorProps = distributorProps;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.staff = staff;
        this.clock = clock;
    }

    // ── the overview ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public TargetsOverview overview(UUID companyId) {
        LocalDate today = ProgrammeCalendar.today(clock);
        List<QuarterTarget> all = targets.findByCompanyIdOrderByQuarterDesc(companyId);
        Map<String, RebatePayout> paid = new HashMap<>();
        payouts.findByCompanyId(companyId).forEach(p -> paid.put(p.getQuarter(), p));
        Quarter currentQuarter = ProgrammeCalendar.quarterOf(today);
        List<RebateTier> tiers = props.rebateTierList();
        CurrentQuarterView current = null;
        List<PastQuarterView> past = new ArrayList<>();
        for (QuarterTarget target : all) {
            Quarter quarter = ProgrammeCalendar.parseQuarter(target.getQuarter());
            if (quarter == null) continue;
            if (quarter.id().equals(currentQuarter.id())) {
                current = currentView(companyId, quarter, target, today, tiers);
            } else if (quarter.end().isBefore(today)) {
                past.add(pastView(companyId, quarter, target, paid.get(quarter.id()), today, tiers));
            }
        }
        past.sort(Comparator.comparing((PastQuarterView p) -> p.quarter().id()).reversed());
        return new TargetsOverview(current, QuarterView.of(currentQuarter), past, tiers.stream().map(TierView::of).toList());
    }

    /** The quarter's purchases: Dithari's closing statement when it has one, else counted from orders up to today. */
    @Transactional(readOnly = true)
    public Totals quarterPurchases(UUID companyId, Quarter quarter, QuarterTarget target, LocalDate today) {
        if (target != null && target.getClosingTotal() != null) {
            return new Totals(Money.of(target.getClosingTotal()), ProgrammeJson.amounts(target.getClosingCategoriesJson()), 0);
        }
        if (quarter.start().isAfter(today)) return Totals.zero();
        return purchases.between(companyId, quarter.start(), quarter.end().isBefore(today) ? quarter.end() : today);
    }

    /** A calendar year's purchases so far, quarter by quarter (marketing fund accrual, annual commitment). */
    @Transactional(readOnly = true)
    public BigDecimal yearPurchases(UUID companyId, int year, LocalDate today) {
        Map<String, QuarterTarget> byQuarter = new HashMap<>();
        targets.findByCompanyIdOrderByQuarterDesc(companyId).forEach(t -> byQuarter.put(t.getQuarter(), t));
        BigDecimal sum = BigDecimal.ZERO;
        for (int number = 1; number <= 4; number++) {
            Quarter quarter = Quarter.of(year, number);
            sum = sum.add(quarterPurchases(companyId, quarter, byQuarter.get(quarter.id()), today).total());
        }
        return Money.of(sum);
    }

    private CurrentQuarterView currentView(UUID companyId, Quarter quarter, QuarterTarget target, LocalDate today,
                                           List<RebateTier> tiers) {
        Totals bought = purchases.between(companyId, quarter.start(), today);
        BigDecimal goal = Money.of(target.getTotal());
        int daysElapsed = (int) Math.min(ProgrammeCalendar.daysBetween(quarter.start(), today) + 1, quarter.days());
        BigDecimal projected = RebateMath.projected(bought.total(), daysElapsed, quarter.days());
        RebateTier tier = RebateMath.tierFor(bought.total(), goal, tiers);
        RebateTier next = RebateMath.nextTierFor(bought.total(), goal, tiers);
        RebateTier projectedTier = RebateMath.tierFor(projected, goal, tiers);
        List<CategoryProgressView> categories = new ArrayList<>();
        ProgrammeJson.amounts(target.getCategoriesJson()).forEach((category, amount) -> {
            BigDecimal bucket = Money.of(bought.categories().getOrDefault(category, BigDecimal.ZERO));
            categories.add(new CategoryProgressView(category, Money.of(amount), bucket, RebateMath.achievementPercent(bucket, amount)));
        });
        return new CurrentQuarterView(QuarterView.of(quarter), goal, bought.total(), bought.orderCount(),
                RebateMath.achievementPercent(bought.total(), goal), TierView.of(tier), RebateMath.rebateAmount(bought.total(), tier),
                TierView.of(next), RebateMath.neededFor(bought.total(), goal, next), daysElapsed,
                (int) Math.max(ProgrammeCalendar.daysBetween(today, quarter.end()), 0), projected,
                RebateMath.achievementPercent(projected, goal), TierView.of(projectedTier),
                RebateMath.rebateAmount(projected, projectedTier), categories);
    }

    private PastQuarterView pastView(UUID companyId, Quarter quarter, QuarterTarget target, RebatePayout payout, LocalDate today,
                                     List<RebateTier> tiers) {
        BigDecimal goal = Money.of(target.getTotal());
        if (payout != null) {
            // A settled quarter shows what was paid: later cancellations do not rewrite it.
            return new PastQuarterView(QuarterView.of(quarter), goal, Money.of(payout.getPurchases()), payout.getAchievementPercent(),
                    ProgrammeInput.plain(payout.getRatePercent()), Money.of(payout.getAmount()), "paid", payoutView(payout),
                    creditNotes.onAccount(companyId, payout.getCreditNoteNumber()));
        }
        BigDecimal bought = quarterPurchases(companyId, quarter, target, today).total();
        RebateTier tier = RebateMath.tierFor(bought, goal, tiers);
        return new PastQuarterView(QuarterView.of(quarter), goal, bought, RebateMath.achievementPercent(bought, goal),
                tier == null ? BigDecimal.ZERO : tier.ratePercent(), RebateMath.rebateAmount(bought, tier),
                tier == null ? "no_rebate" : "pending", null, false);
    }

    private static RebatePayoutView payoutView(RebatePayout payout) {
        return new RebatePayoutView(payout.getQuarter(), Money.of(payout.getPurchases()), payout.getAchievementPercent(),
                ProgrammeInput.plain(payout.getRatePercent()), Money.of(payout.getAmount()), payout.getCreditNoteNumber(),
                payout.getPaidAt());
    }

    // ── Dithari ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public AdminTargets adminTargets(UUID companyId) {
        CompanyRef company = companyRef(companyId);
        List<QuarterTargetView> views = targets.findByCompanyIdOrderByQuarterDesc(companyId).stream().map(TargetService::view).toList();
        return new AdminTargets(company, views, overview(companyId), catalog.findItemGroups());
    }

    @Transactional
    public QuarterTargetView set(UUID companyId, String quarterId, TargetInput input) {
        companyRef(companyId);
        Quarter quarter = quarter(quarterId);
        if (payouts.existsByCompanyIdAndQuarter(companyId, quarter.id())) {
            throw DistributorException.conflict("rebate_settled", "This quarter's rebate is settled; its target can no longer change");
        }
        if (input == null) throw targetInvalid("total", "Enter the target");
        BigDecimal total = amount(input.total(), "total", true);
        Map<String, BigDecimal> categories = categories(input.categories(), "categories");
        BigDecimal sum = categories.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(total) > 0) throw targetInvalid("categories", "The item group targets add up to more than the total");
        BigDecimal closingTotal = null;
        Map<String, BigDecimal> closingCategories = null;
        if (input.closingPurchases() != null) {
            if (!quarter.end().isBefore(ProgrammeCalendar.today(clock))) {
                throw targetInvalid("closingPurchases", "A closing statement is only for a quarter that has ended");
            }
            ClosingInput closing = input.closingPurchases();
            closingTotal = amount(closing.total(), "closingPurchases.total", false);
            closingCategories = categories(closing.categories(), "closingPurchases.categories");
        }
        QuarterTarget target = targets.findByCompanyIdAndQuarter(companyId, quarter.id()).orElseGet(QuarterTarget::new);
        target.setCompanyId(companyId);
        target.setQuarter(quarter.id());
        target.setTotal(total);
        target.setCategoriesJson(ProgrammeJson.write(categories));
        target.setClosingTotal(closingTotal);
        target.setClosingCategoriesJson(closingCategories == null ? null : ProgrammeJson.write(closingCategories));
        target.setUpdatedByName(staff.displayName());
        QuarterTarget saved = targets.save(target);
        audit.success("DISTRIBUTOR_TARGET_SET", "DistributorQuarterTarget", saved.getId(), "companyId", companyId,
                "quarter", quarter.id(), "total", total, "closing", closingTotal);
        return view(saved);
    }

    @Transactional
    public void delete(UUID companyId, String quarterId) {
        Quarter quarter = quarter(quarterId);
        QuarterTarget target = targets.findByCompanyIdAndQuarter(companyId, quarter.id()).orElseThrow(DistributorException::notFound);
        if (payouts.existsByCompanyIdAndQuarter(companyId, quarter.id())) {
            throw DistributorException.conflict("rebate_settled", "This quarter's rebate is settled; its target stays on record");
        }
        targets.delete(target);
        audit.success("DISTRIBUTOR_TARGET_DELETE", "DistributorQuarterTarget", target.getId(), "companyId", companyId,
                "quarter", quarter.id());
    }

    /** Pays a closed quarter's earned rebate as a credit note, once. */
    @Transactional
    public RebatePayoutView settle(UUID companyId, String quarterId) {
        companyRef(companyId);
        Quarter quarter = quarter(quarterId);
        LocalDate today = ProgrammeCalendar.today(clock);
        QuarterTarget target = targets.findByCompanyIdAndQuarter(companyId, quarter.id())
                .orElseThrow(() -> DistributorException.conflict("rebate_nothing_to_settle", "There is no target for this quarter"));
        if (!quarter.end().isBefore(today)) throw DistributorException.conflict("quarter_open", "The quarter has not ended yet");
        if (payouts.existsByCompanyIdAndQuarter(companyId, quarter.id())) {
            throw DistributorException.conflict("rebate_settled", "This quarter's rebate is already settled");
        }
        BigDecimal goal = Money.of(target.getTotal());
        BigDecimal bought = quarterPurchases(companyId, quarter, target, today).total();
        RebateTier tier = RebateMath.tierFor(bought, goal, props.rebateTierList());
        BigDecimal amount = RebateMath.rebateAmount(bought, tier);
        if (tier == null || amount.signum() <= 0) {
            throw DistributorException.conflict("rebate_nothing_to_settle", "The quarter's purchases did not reach the first rebate tier");
        }
        String currency = distributorProps.getCurrency();
        String actor = staff.displayName();
        ProgrammeCreditNotes.Issued note = creditNotes.issue(new ProgrammeCreditNotes.Issue(companyId,
                ProgrammeCreditNotes.Source.REBATE, companyId + "/" + quarter.id(), amount, currency,
                "Rebate Q" + quarter.number() + " " + quarter.year() + ": " + tier.ratePercent().toPlainString() + "% of "
                        + currency + " " + bought.toPlainString(), staff.userId(), actor));
        RebatePayout payout = new RebatePayout();
        payout.setCompanyId(companyId);
        payout.setQuarter(quarter.id());
        payout.setPurchases(bought);
        payout.setAchievementPercent(RebateMath.achievementPercent(bought, goal));
        payout.setRatePercent(tier.ratePercent());
        payout.setAmount(note.amount());
        payout.setCreditNoteNumber(note.number());
        payout.setPaidAt(Instant.now(clock));
        payout.setPaidByUserId(staff.userId());
        payout.setPaidByName(actor);
        RebatePayout saved;
        try {
            saved = payouts.saveAndFlush(payout);
        } catch (DataIntegrityViolationException e) {
            throw DistributorException.conflict("rebate_settled", "This quarter's rebate is already settled");
        }
        audit.success("DISTRIBUTOR_REBATE_SETTLE", "DistributorRebatePayout", saved.getId(), "companyId", companyId,
                "quarter", quarter.id(), "amount", saved.getAmount(), "creditNote", note.number());
        mailer.rebateSettled(companyId, quarter.number(), quarter.year(), saved.getAmount(), currency, note.number());
        notices.publish(companyId, Set.of(Role.OWNER, Role.FINANCE), Set.of(), "rebate_settled",
                ProgrammeNotices.params("quarter", quarter.number(), "year", quarter.year(),
                        "amount", formatMoney(saved.getAmount(), currency), "creditNoteId", note.number()), "/targets");
        return payoutView(saved);
    }

    /** Closed quarters with a target, across companies or for one, newest first: what to settle and what was paid. */
    @Transactional(readOnly = true)
    public List<AdminRebateView> rebates(String status, UUID companyId) {
        String wanted = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        if (wanted != null && !Set.of("pending", "paid", "no_rebate").contains(wanted)) {
            throw DistributorException.invalid("status", "Use pending, paid or no_rebate");
        }
        LocalDate today = ProgrammeCalendar.today(clock);
        List<RebateTier> tiers = props.rebateTierList();
        List<QuarterTarget> all = companyId == null ? targets.findAllByOrderByQuarterDesc()
                : targets.findByCompanyIdOrderByQuarterDesc(companyId);
        Map<UUID, Map<String, RebatePayout>> paidBy = new HashMap<>();
        Map<UUID, CompanyRef> refs = companies.refs(all.stream().map(QuarterTarget::getCompanyId).toList());
        List<AdminRebateView> out = new ArrayList<>();
        for (QuarterTarget target : all) {
            Quarter quarter = ProgrammeCalendar.parseQuarter(target.getQuarter());
            if (quarter == null || !quarter.end().isBefore(today)) continue;
            Map<String, RebatePayout> paid = paidBy.computeIfAbsent(target.getCompanyId(), id -> {
                Map<String, RebatePayout> m = new HashMap<>();
                payouts.findByCompanyId(id).forEach(p -> m.put(p.getQuarter(), p));
                return m;
            });
            PastQuarterView view = pastView(target.getCompanyId(), quarter, target, paid.get(quarter.id()), today, tiers);
            if (wanted == null || wanted.equals(view.status())) out.add(new AdminRebateView(view, refs.get(target.getCompanyId())));
            if (out.size() >= 500) break;
        }
        return out;
    }

    // ── summary helpers ──────────────────────────────────────────────────────────

    /** A closed quarter's rebates earned but not paid yet, in total. */
    @Transactional(readOnly = true)
    public BigDecimal rebateAwaitingPayment(UUID companyId) {
        return overview(companyId).past().stream().filter(p -> "pending".equals(p.status())).map(PastQuarterView::rebate)
                .reduce(Money.ZERO, BigDecimal::add);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private CompanyRef companyRef(UUID companyId) {
        CompanyRef ref = companyId == null ? null : companies.ref(companyId);
        if (ref == null) throw DistributorException.badRequest("company_not_found", "That distributor was not found");
        return ref;
    }

    private static Quarter quarter(String id) {
        Quarter quarter = ProgrammeCalendar.parseQuarter(id);
        if (quarter == null) throw DistributorException.badRequest("quarter_invalid", "Use a quarter such as 2026-Q4");
        return quarter;
    }

    private static BigDecimal amount(BigDecimal value, String field, boolean positive) {
        if (value == null || (positive ? value.signum() <= 0 : value.signum() < 0) || value.compareTo(MAX_TARGET) > 0
                || !Money.hasCents(value)) {
            throw targetInvalid(field, "Enter an amount " + (positive ? "above" : "of at least") + " 0 with at most two decimals");
        }
        return Money.of(value);
    }

    private static Map<String, BigDecimal> categories(Map<String, BigDecimal> input, String field) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        if (input == null) return out;
        if (input.size() > 50) throw targetInvalid(field, "At most 50 item groups");
        input.forEach((group, value) -> {
            String name = group == null ? "" : group.trim();
            if (name.isEmpty() || name.length() > 140) throw targetInvalid(field, "An item group name is empty or too long");
            if (out.containsKey(name)) throw targetInvalid(field, "An item group is listed twice");
            out.put(name, amount(value, field, false));
        });
        return out;
    }

    private static QuarterTargetView view(QuarterTarget target) {
        return new QuarterTargetView(target.getQuarter(), Money.of(target.getTotal()), ProgrammeJson.amounts(target.getCategoriesJson()),
                target.getClosingTotal() == null ? null
                        : new ClosingView(Money.of(target.getClosingTotal()), ProgrammeJson.amounts(target.getClosingCategoriesJson())),
                target.getUpdatedAt(), target.getUpdatedByName());
    }

    private static DistributorException targetInvalid(String field, String message) {
        return DistributorException.badRequest("target_invalid", message).with("field", field);
    }

    /** "USD 1,234.56", for notification texts. */
    static String formatMoney(BigDecimal amount, String currency) {
        DecimalFormat format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH));
        return (currency == null ? "" : currency + " ") + format.format(Money.of(amount));
    }
}
