package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeJson;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammeTerritory;
import com.buyology.ecommerce.distributor.programme.SkuDirectory;
import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller.PriceLevel;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller.Status;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.AddressInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.AddressView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.AdminResellerView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ContactInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ContactView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.EventView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.InviteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.InviteView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.LevelInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ManagerView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.NoteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.NoteView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.PriceLevelView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.PriceLevelsInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ReasonInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerConfigView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerCounts;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerDetailView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerRowView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerUpdate;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.StatsView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.SuspensionView;
import com.buyology.ecommerce.distributor.sellout.SellOutData;
import com.buyology.ecommerce.distributor.sellout.SellOutData.PeriodLines;
import com.buyology.ecommerce.distributor.sellout.SellOutLineRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The distributor's reseller network (the dashboard's {@code resellers/index.ts} and {@code invite.ts}), with
 * every rule run on the server: who may do what is checked by the controller, the company scope here.
 */
@Service
public class ResellerService {

    /** New invites per company per day: room for real growth, not for using Dithari's mail as a bulk sender. */
    static final int DAILY_INVITES = 50;
    static final int MAX_SENDS = 5;
    static final Duration RESEND_COOLDOWN = Duration.ofMinutes(10);

    private static final TypeReference<List<ContactView>> CONTACTS = new TypeReference<>() {};
    private static final TypeReference<List<AddressView>> ADDRESSES = new TypeReference<>() {};

    private final DistributorResellerRepository resellers;
    private final ResellerNoteRepository notes;
    private final ResellerEventRepository events;
    private final ResellerPriceLevelRepository levels;
    private final DistributorMemberRepository members;
    private final SellOutLineRepository sellOutLines;
    private final SellOutData sellOut;
    private final SkuDirectory skus;
    private final ProgrammeTerritory territory;
    private final ProgrammeCompanies companies;
    private final ProgrammeProperties props;
    private final DistributorProperties distributorProps;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final Clock clock;

    @Autowired
    public ResellerService(DistributorResellerRepository resellers, ResellerNoteRepository notes, ResellerEventRepository events,
                           ResellerPriceLevelRepository levels, DistributorMemberRepository members,
                           SellOutLineRepository sellOutLines, SellOutData sellOut, SkuDirectory skus,
                           ProgrammeTerritory territory, ProgrammeCompanies companies, ProgrammeProperties props,
                           DistributorProperties distributorProps, ProgrammeMailer mailer, ProgrammeNotices notices,
                           DistributorAudit audit) {
        this(resellers, notes, events, levels, members, sellOutLines, sellOut, skus, territory, companies, props,
                distributorProps, mailer, notices, audit, Clock.systemUTC());
    }

    ResellerService(DistributorResellerRepository resellers, ResellerNoteRepository notes, ResellerEventRepository events,
                    ResellerPriceLevelRepository levels, DistributorMemberRepository members,
                    SellOutLineRepository sellOutLines, SellOutData sellOut, SkuDirectory skus,
                    ProgrammeTerritory territory, ProgrammeCompanies companies, ProgrammeProperties props,
                    DistributorProperties distributorProps, ProgrammeMailer mailer, ProgrammeNotices notices,
                    DistributorAudit audit, Clock clock) {
        this.resellers = resellers;
        this.notes = notes;
        this.events = events;
        this.levels = levels;
        this.members = members;
        this.sellOutLines = sellOutLines;
        this.sellOut = sellOut;
        this.skus = skus;
        this.territory = territory;
        this.companies = companies;
        this.props = props;
        this.distributorProps = distributorProps;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.clock = clock;
    }

    // ── reads ────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ResellerRowView> list(UUID companyId) {
        List<DistributorReseller> all = resellers.findByCompanyIdOrderByCompanyNameAsc(companyId);
        Figures figures = figures(companyId, all);
        Map<UUID, String> managers = managerNames(companyId);
        List<ResellerRowView> out = new ArrayList<>();
        for (DistributorReseller reseller : all) {
            ResellerFigures.Totals totals = figures.totals.getOrDefault(reseller.getId(), null);
            ResellerView view = view(reseller, List.of(), List.of(), totals);
            out.add(new ResellerRowView(view, managers.get(reseller.getAccountManagerId()), primary(view.contacts()),
                    stats(figures.year, totals)));
        }
        out.sort(Comparator.comparing(row -> row.reseller().company(), String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    @Transactional(readOnly = true)
    public ResellerDetailView get(UUID companyId, UUID id) {
        DistributorReseller reseller = find(companyId, id);
        Figures figures = figures(companyId, List.of(reseller));
        ResellerFigures.Totals totals = figures.totals.get(reseller.getId());
        ResellerView view = full(reseller, totals);
        BigDecimal discount = figures.discountOf.getOrDefault(reseller.getId(), BigDecimal.ZERO);
        return new ResellerDetailView(view, managerNames(companyId).get(reseller.getAccountManagerId()), primary(view.contacts()),
                stats(figures.year, totals),
                ResellerFigures.months(figures.reported, reseller.getId(), figures.skus, discount),
                ResellerFigures.topProducts(figures.reported, reseller.getId(), figures.skus, discount));
    }

    @Transactional(readOnly = true)
    public ResellerConfigView config(UUID companyId) {
        Map<PriceLevel, BigDecimal> discounts = discounts(companyId);
        List<PriceLevelView> priceLevels = new ArrayList<>();
        for (PriceLevel level : PriceLevel.values()) priceLevels.add(new PriceLevelView(level.api(), discounts.get(level)));
        return new ResellerConfigView(priceLevels, territory.of(companyId), distributorProps.getCurrency());
    }

    @Transactional(readOnly = true)
    public List<ManagerView> managers(UUID companyId) {
        return members.findByCompanyIdAndStatusAndRoleIn(companyId, DistributorMember.Status.ACTIVE,
                        List.of(DistributorMember.Role.values())).stream()
                .sorted(Comparator.comparing(DistributorMember::getName, String.CASE_INSENSITIVE_ORDER))
                .map(m -> new ManagerView(m.getId(), m.getName())).toList();
    }

    @Transactional(readOnly = true)
    public ResellerCounts counts(UUID companyId) {
        return new ResellerCounts(resellers.countByCompanyIdAndStatus(companyId, Status.ACTIVE),
                resellers.countByCompanyIdAndStatus(companyId, Status.SUSPENDED),
                resellers.countByCompanyIdAndStatus(companyId, Status.INVITED));
    }

    /** Dithari staff: a distributor's network, read only. */
    @Transactional(readOnly = true)
    public List<AdminResellerView> adminList(UUID companyId) {
        CompanyRef company = companies.ref(companyId);
        if (company == null) throw DistributorException.badRequest("company_not_found", "That distributor was not found");
        return list(companyId).stream()
                .map(row -> new AdminResellerView(row.reseller(), row.accountManagerName(), row.primaryContact(), row.stats(), company))
                .toList();
    }

    /** Resellers of the company by id, for other areas (sell-out values, lead conversion). */
    @Transactional(readOnly = true)
    public Map<UUID, DistributorReseller> byId(UUID companyId) {
        return resellers.findByCompanyIdOrderByCompanyNameAsc(companyId).stream()
                .collect(Collectors.toMap(DistributorReseller::getId, Function.identity()));
    }

    /** Each level's discount in percent: the company's own, else the default. */
    @Transactional(readOnly = true)
    public Map<PriceLevel, BigDecimal> discounts(UUID companyId) {
        Map<PriceLevel, BigDecimal> out = new EnumMap<>(PriceLevel.class);
        List<BigDecimal> defaults = props.defaultResellerDiscounts();
        PriceLevel[] all = PriceLevel.values();
        for (int i = 0; i < all.length; i++) out.put(all[i], ProgrammeInput.plain(defaults.get(i)));
        for (ResellerPriceLevel own : levels.findByCompanyId(companyId)) {
            out.put(own.getLevel(), ProgrammeInput.plain(own.getDiscountPercent()));
        }
        return out;
    }

    // ── price levels ─────────────────────────────────────────────────────────────

    @Transactional
    public ResellerConfigView setPriceLevels(DistributorPrincipal me, PriceLevelsInput input) {
        if (input == null || input.priceLevels() == null || input.priceLevels().size() != PriceLevel.values().length) {
            throw priceLevelsInvalid();
        }
        Map<PriceLevel, BigDecimal> wanted = new EnumMap<>(PriceLevel.class);
        for (PriceLevelView level : input.priceLevels()) {
            PriceLevel id = level == null ? null : PriceLevel.fromApi(level.id());
            BigDecimal discount = level == null ? null : level.discountPercent();
            if (id == null || wanted.containsKey(id) || discount == null || discount.signum() < 0
                    || discount.compareTo(new BigDecimal("90")) > 0 || !Money.hasCents(discount)) {
                throw priceLevelsInvalid();
            }
            wanted.put(id, discount);
        }
        Map<PriceLevel, ResellerPriceLevel> existing = new EnumMap<>(PriceLevel.class);
        levels.findByCompanyId(me.companyId()).forEach(l -> existing.put(l.getLevel(), l));
        Instant now = clock.instant();
        wanted.forEach((level, discount) -> {
            ResellerPriceLevel row = existing.get(level);
            if (row == null) {
                row = new ResellerPriceLevel();
                row.setCompanyId(me.companyId());
                row.setLevel(level);
            }
            row.setDiscountPercent(Money.of(discount));
            row.setUpdatedAt(now);
            row.setUpdatedByName(me.name());
            levels.save(row);
        });
        audit.success("DISTRIBUTOR_RESELLER_PRICE_LEVELS", "DistributorCompany", me.companyId(),
                "level_1", wanted.get(PriceLevel.LEVEL_1), "level_2", wanted.get(PriceLevel.LEVEL_2),
                "level_3", wanted.get(PriceLevel.LEVEL_3));
        return config(me.companyId());
    }

    // ── invites ──────────────────────────────────────────────────────────────────

    @Transactional
    public ResellerView invite(DistributorPrincipal me, InviteInput input) {
        return full(createInvite(me, input, null), null);
    }

    /**
     * Creates a reseller invite (a record and an email to its contact). Used by the invite form and by lead
     * conversion, which passes the lead's number so both records point at each other.
     */
    @Transactional
    public DistributorReseller createInvite(DistributorPrincipal me, InviteInput input, String leadNumber) {
        if (input == null) throw DistributorException.invalid("company", "Fill in the reseller's details");
        String company = text(input.company(), 2, 120, "company");
        String contactName = text(input.contactName(), 2, 80, "contactName");
        String email = email(input.email(), "email");
        String phone = phone(input.phone(), "phone");
        String city = text(input.city(), 1, 60, "city");
        String country = territoryCountry(me.companyId(), input.country(), "country");
        PriceLevel level = PriceLevel.fromApi(input.priceLevel());
        if (level == null) throw DistributorException.invalid("priceLevel", "Choose a price level");
        UUID manager = activeManager(me.companyId(), input.accountManagerId());

        List<DistributorReseller> network = resellers.findByCompanyIdOrderByCompanyNameAsc(me.companyId());
        requireUnique(network, null, company, List.of(email));
        Instant now = clock.instant();
        if (resellers.countByCompanyIdAndCreatedAtAfter(me.companyId(), now.minus(Duration.ofDays(1))) >= DAILY_INVITES) {
            throw new DistributorException(HttpStatus.TOO_MANY_REQUESTS, "invite_limit",
                    "You have sent the most invites allowed today. Try again tomorrow.");
        }

        DistributorReseller reseller = new DistributorReseller();
        reseller.setCompanyId(me.companyId());
        reseller.setCompanyName(company);
        reseller.setCity(city);
        reseller.setCountry(country);
        reseller.setStatus(Status.INVITED);
        reseller.setPriceLevel(level);
        reseller.setAccountManagerId(manager);
        reseller.setContactsJson(ProgrammeJson.write(List.of(
                new ContactView(UUID.randomUUID().toString(), contactName, "", email, phone, true))));
        reseller.setAddressesJson("[]");
        reseller.setInviteEmail(email);
        reseller.setInviteSentAt(now);
        reseller.setInviteLastSentAt(now);
        reseller.setInviteSendCount(1);
        reseller.setLeadNumber(leadNumber);
        reseller.setCreatedAt(now);
        DistributorReseller saved = resellers.saveAndFlush(reseller);
        events.save(new ResellerEvent(saved.getId(), "invited", now, me.name()));
        if (leadNumber != null) {
            events.save(new ResellerEvent(saved.getId(), "converted_from_lead", now.plusMillis(1), me.name()).lead(leadNumber));
        }
        audit.success("DISTRIBUTOR_RESELLER_INVITE", "DistributorReseller", saved.getId(), "companyId", me.companyId(),
                "level", level.api(), "lead", leadNumber);
        sendInvite(me.companyId(), saved, contactName, email);
        return saved;
    }

    @Transactional
    public ResellerView resendInvite(DistributorPrincipal me, UUID id) {
        DistributorReseller reseller = find(me.companyId(), id);
        if (reseller.getStatus() != Status.INVITED || reseller.getInviteEmail() == null) {
            throw DistributorException.conflict("not_invited", "This reseller is not waiting on an invite");
        }
        Instant now = clock.instant();
        if (reseller.getInviteSendCount() >= MAX_SENDS) {
            throw new DistributorException(HttpStatus.TOO_MANY_REQUESTS, "invite_limit",
                    "This invite was sent " + MAX_SENDS + " times already. Contact the reseller directly.");
        }
        if (reseller.getInviteLastSentAt() != null && reseller.getInviteLastSentAt().isAfter(now.minus(RESEND_COOLDOWN))) {
            throw new DistributorException(HttpStatus.TOO_MANY_REQUESTS, "invite_cooldown",
                    "The invite was just sent. Wait a few minutes before sending it again.");
        }
        reseller.setInviteLastSentAt(now);
        reseller.setInviteSendCount(reseller.getInviteSendCount() + 1);
        resellers.save(reseller);
        events.save(new ResellerEvent(reseller.getId(), "invite_resent", now, me.name()));
        audit.success("DISTRIBUTOR_RESELLER_INVITE_RESEND", "DistributorReseller", reseller.getId(),
                "count", reseller.getInviteSendCount());
        ContactView contact = primary(contacts(reseller));
        sendInvite(me.companyId(), reseller, contact == null ? null : contact.name(), reseller.getInviteEmail());
        return full(reseller, null);
    }

    /** The reseller has joined (it confirmed outside the platform): invited → active. */
    @Transactional
    public ResellerView activate(DistributorPrincipal me, UUID id) {
        DistributorReseller reseller = find(me.companyId(), id);
        if (reseller.getStatus() != Status.INVITED) {
            throw DistributorException.conflict("not_invited", "Only an invited reseller can be marked as joined");
        }
        Instant now = clock.instant();
        reseller.setStatus(Status.ACTIVE);
        reseller.setJoinedAt(now);
        resellers.save(reseller);
        events.save(new ResellerEvent(reseller.getId(), "joined", now, ""));
        audit.success("DISTRIBUTOR_RESELLER_ACTIVATE", "DistributorReseller", reseller.getId(), "by", me.memberId());
        notices.publish(me.companyId(), Set.of(DistributorMember.Role.OWNER, DistributorMember.Role.BUYER), Set.of(),
                "reseller_joined", ProgrammeNotices.params("company", reseller.getCompanyName()), "/resellers/" + reseller.getId());
        return full(reseller, null);
    }

    // ── edits ────────────────────────────────────────────────────────────────────

    @Transactional
    public ResellerView update(DistributorPrincipal me, UUID id, ResellerUpdate input) {
        DistributorReseller reseller = find(me.companyId(), id);
        if (input == null) return full(reseller, null);
        String company = input.company() == null ? reseller.getCompanyName() : text(input.company(), 2, 120, "company");
        List<ContactView> contacts = input.contacts() == null ? contacts(reseller) : contacts(input.contacts(), contacts(reseller));
        List<AddressView> addresses = input.addresses() == null ? addresses(reseller)
                : addresses(me.companyId(), input.addresses(), addresses(reseller));
        requireUnique(resellers.findByCompanyIdOrderByCompanyNameAsc(me.companyId()), reseller.getId(), company,
                contacts.stream().map(ContactView::email).toList());
        reseller.setCompanyName(company);
        if (input.city() != null) reseller.setCity(text(input.city(), 1, 60, "city"));
        if (input.country() != null) reseller.setCountry(territoryCountry(me.companyId(), input.country(), "country"));
        if (input.accountManagerId() != null) reseller.setAccountManagerId(activeManager(me.companyId(), input.accountManagerId()));
        reseller.setContactsJson(ProgrammeJson.write(contacts));
        reseller.setAddressesJson(ProgrammeJson.write(addresses));
        resellers.save(reseller);
        audit.success("DISTRIBUTOR_RESELLER_UPDATE", "DistributorReseller", reseller.getId(), "contacts", contacts.size(),
                "addresses", addresses.size());
        return full(reseller, null);
    }

    @Transactional
    public ResellerView changeLevel(DistributorPrincipal me, UUID id, LevelInput input) {
        PriceLevel level = input == null ? null : PriceLevel.fromApi(input.level());
        if (level == null) throw DistributorException.invalid("level", "Choose a price level");
        String reason = input.reason() == null ? "" : input.reason().trim();
        if (reason.length() > 500) throw DistributorException.invalid("reason", "Keep the reason under 500 characters");
        DistributorReseller reseller = find(me.companyId(), id);
        if (reseller.getPriceLevel() == level) return full(reseller, null);
        PriceLevel from = reseller.getPriceLevel();
        reseller.setPriceLevel(level);
        resellers.save(reseller);
        events.save(new ResellerEvent(reseller.getId(), "level_changed", clock.instant(), me.name())
                .levels(from.api(), level.api()).reason(reason.isEmpty() ? null : reason));
        audit.success("DISTRIBUTOR_RESELLER_LEVEL", "DistributorReseller", reseller.getId(), "from", from.api(), "to", level.api());
        return full(reseller, null);
    }

    @Transactional
    public ResellerView suspend(DistributorPrincipal me, UUID id, ReasonInput input) {
        String reason = reason(input);
        DistributorReseller reseller = find(me.companyId(), id);
        if (reseller.getStatus() != Status.ACTIVE) throw DistributorException.conflict("not_active", "Only an active reseller can be suspended");
        Instant now = clock.instant();
        reseller.setStatus(Status.SUSPENDED);
        reseller.setSuspendedAt(now);
        reseller.setSuspendedBy(me.name());
        reseller.setSuspensionReason(reason);
        resellers.save(reseller);
        events.save(new ResellerEvent(reseller.getId(), "suspended", now, me.name()).reason(reason));
        audit.success("DISTRIBUTOR_RESELLER_SUSPEND", "DistributorReseller", reseller.getId(), "by", me.memberId());
        return full(reseller, null);
    }

    @Transactional
    public ResellerView reactivate(DistributorPrincipal me, UUID id, ReasonInput input) {
        String reason = reason(input);
        DistributorReseller reseller = find(me.companyId(), id);
        if (reseller.getStatus() != Status.SUSPENDED) throw DistributorException.conflict("not_suspended", "This reseller is not suspended");
        reseller.setStatus(Status.ACTIVE);
        reseller.setSuspendedAt(null);
        reseller.setSuspendedBy(null);
        reseller.setSuspensionReason(null);
        resellers.save(reseller);
        events.save(new ResellerEvent(reseller.getId(), "reactivated", clock.instant(), me.name()).reason(reason));
        audit.success("DISTRIBUTOR_RESELLER_REACTIVATE", "DistributorReseller", reseller.getId(), "by", me.memberId());
        return full(reseller, null);
    }

    @Transactional
    public ResellerView addNote(DistributorPrincipal me, UUID id, NoteInput input) {
        String text = input == null || input.text() == null ? "" : input.text().trim();
        if (text.isEmpty() || text.length() > 2000) throw DistributorException.badRequest("note_required", "Write a note (up to 2,000 characters)");
        DistributorReseller reseller = find(me.companyId(), id);
        notes.save(new ResellerNote(reseller.getId(), me.memberId(), me.name(), text, clock.instant()));
        audit.success("DISTRIBUTOR_RESELLER_NOTE", "DistributorReseller", reseller.getId(), "length", text.length());
        return full(reseller, null);
    }

    /** Deletes a reseller no submitted sell-out line names (an invite not yet accepted, or one never reported). */
    @Transactional
    public void delete(DistributorPrincipal me, UUID id) {
        DistributorReseller reseller = find(me.companyId(), id);
        if (sellOutLines.existsByResellerId(reseller.getId())) {
            throw DistributorException.conflict("reseller_in_use",
                    "Sell-out reports name this reseller, so it stays on record. Suspend it instead.");
        }
        resellers.delete(reseller);
        audit.success("DISTRIBUTOR_RESELLER_DELETE", "DistributorReseller", id, "status", reseller.getStatus().api());
    }

    // ── export ───────────────────────────────────────────────────────────────────

    /** The list as CSV (the dashboard's export columns, English headers), safe to open in a spreadsheet. */
    @Transactional(readOnly = true)
    public String exportCsv(UUID companyId) {
        Map<PriceLevel, BigDecimal> discounts = discounts(companyId);
        List<ResellerRowView> rows = list(companyId);
        int year = rows.isEmpty() ? currentYear() : rows.get(0).stats().year();
        StringBuilder out = new StringBuilder("﻿");
        row(out, "Company", "City", "Country", "Status", "Price level", "Discount %", "Last order", "Units " + year,
                "Value " + year, "Account manager", "Contact", "Email", "Phone");
        for (ResellerRowView row : rows) {
            ResellerView r = row.reseller();
            PriceLevel level = PriceLevel.fromApi(r.priceLevel());
            ContactView contact = row.primaryContact();
            row(out, r.company(), r.city(), r.country(), r.status(), r.priceLevel(),
                    level == null ? "" : discounts.get(level).toPlainString(),
                    r.lastOrderAt() == null ? "" : ProgrammeCalendar.dateOf(r.lastOrderAt()).toString(),
                    String.valueOf(row.stats().units()), row.stats().value().toPlainString(),
                    row.accountManagerName() == null ? "" : row.accountManagerName(),
                    contact == null ? "" : contact.name(), contact == null ? "" : contact.email(),
                    contact == null ? "" : contact.phone());
        }
        return out.toString();
    }

    private static void row(StringBuilder out, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) out.append(',');
            out.append(csvCell(cells[i]));
        }
        out.append("\r\n");
    }

    /** One CSV cell: a cell a spreadsheet would read as a formula gets a leading apostrophe; quotes are doubled. */
    static String csvCell(String value) {
        String v = value == null ? "" : value;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            v = "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private record Figures(int year, List<PeriodLines> reported, Map<String, SkuFacts> skus, Map<UUID, BigDecimal> discountOf,
                           Map<UUID, ResellerFigures.Totals> totals) {}

    private Figures figures(UUID companyId, Collection<DistributorReseller> forResellers) {
        int year = currentYear();
        List<PeriodLines> reported = sellOut.reported(companyId);
        Set<String> codes = new HashSet<>();
        reported.forEach(p -> p.lines().forEach(l -> codes.add(l.getSku())));
        Map<String, SkuFacts> facts = skus.lookup(codes);
        Map<PriceLevel, BigDecimal> discounts = discounts(companyId);
        Map<UUID, BigDecimal> discountOf = new HashMap<>();
        // Every reseller named in the reports gets its level, so totals of others are never priced at list.
        for (DistributorReseller r : resellers.findByCompanyIdOrderByCompanyNameAsc(companyId)) {
            discountOf.put(r.getId(), discounts.get(r.getPriceLevel()));
        }
        forResellers.forEach(r -> discountOf.put(r.getId(), discounts.get(r.getPriceLevel())));
        return new Figures(year, reported, facts, discountOf, ResellerFigures.totals(reported, year, facts, discountOf));
    }

    private int currentYear() {
        return ProgrammeCalendar.currentPeriod(clock.instant(), props.safeSellOutDueDay()).getYear();
    }

    private static StatsView stats(int year, ResellerFigures.Totals totals) {
        return totals == null ? new StatsView(year, 0, Money.ZERO) : new StatsView(year, totals.units(), totals.value());
    }

    private DistributorReseller find(UUID companyId, UUID id) {
        return resellers.findByIdAndCompanyId(id, companyId).orElseThrow(DistributorException::notFound);
    }

    private ResellerView full(DistributorReseller reseller, ResellerFigures.Totals totals) {
        ResellerFigures.Totals t = totals;
        if (t == null) t = figures(reseller.getCompanyId(), List.of(reseller)).totals.get(reseller.getId());
        return view(reseller, notes.findByResellerIdOrderByCreatedAtDesc(reseller.getId()),
                events.findByResellerIdOrderByOccurredAtDesc(reseller.getId()), t);
    }

    ResellerView view(DistributorReseller r, List<ResellerNote> noteRows, List<ResellerEvent> eventRows,
                      ResellerFigures.Totals totals) {
        YearMonth last = totals == null ? null : totals.lastPurchase();
        return new ResellerView(r.getId(), r.getCompanyName(), r.getCity(), r.getCountry(), r.getStatus().api(),
                r.getPriceLevel().api(), r.getAccountManagerId(), contacts(r), addresses(r),
                noteRows.stream().map(n -> new NoteView(n.getId(), n.getCreatedAt(), n.getAuthorName(), n.getBody())).toList(),
                eventRows.stream().map(e -> new EventView(e.getId(), e.getOccurredAt(), e.getKind(), e.getByName(), e.getReason(),
                        e.getFromLevel(), e.getToLevel(), e.getLeadNumber())).toList(),
                r.getCreatedAt(),
                r.getInviteEmail() == null ? null : new InviteView(r.getInviteEmail(), r.getInviteSentAt(),
                        r.getInviteLastSentAt(), r.getInviteSendCount()),
                r.getJoinedAt(),
                r.getStatus() == Status.SUSPENDED ? new SuspensionView(r.getSuspendedAt(), r.getSuspendedBy(), r.getSuspensionReason()) : null,
                last == null ? null : ProgrammeCalendar.periodStart(last), last == null ? null : last.toString(),
                r.getLeadNumber());
    }

    private Map<UUID, String> managerNames(UUID companyId) {
        Map<UUID, String> out = new HashMap<>();
        members.findByCompanyIdOrderByCreatedAtAsc(companyId).stream()
                .filter(m -> m.getStatus() == DistributorMember.Status.ACTIVE)
                .forEach(m -> out.put(m.getId(), m.getName()));
        return out;
    }

    static List<ContactView> contacts(DistributorReseller r) {
        return ProgrammeJson.read(r.getContactsJson(), CONTACTS, new ArrayList<>());
    }

    static List<AddressView> addresses(DistributorReseller r) {
        return ProgrammeJson.read(r.getAddressesJson(), ADDRESSES, new ArrayList<>());
    }

    static ContactView primary(List<ContactView> contacts) {
        if (contacts == null || contacts.isEmpty()) return null;
        return contacts.stream().filter(ContactView::primary).findFirst().orElse(contacts.get(0));
    }

    private List<ContactView> contacts(List<ContactInput> input, List<ContactView> current) {
        if (input.isEmpty() || input.size() > 10) throw DistributorException.invalid("contacts", "Keep 1 to 10 contacts");
        Set<String> known = current.stream().map(ContactView::id).collect(Collectors.toSet());
        List<ContactView> out = new ArrayList<>();
        int primaries = 0;
        for (int i = 0; i < input.size(); i++) {
            ContactInput c = input.get(i);
            if (c == null) throw DistributorException.invalid("contacts", "A contact is empty");
            String field = "contacts." + i + ".";
            String title = c.title() == null ? "" : c.title().trim();
            if (title.length() > 60) throw DistributorException.invalid(field + "title", "Keep the job title under 60 characters");
            boolean isPrimary = Boolean.TRUE.equals(c.primary());
            if (isPrimary) primaries++;
            String id = c.id() != null && known.contains(c.id()) ? c.id() : UUID.randomUUID().toString();
            out.add(new ContactView(id, text(c.name(), 2, 80, field + "name"), title, email(c.email(), field + "email"),
                    phone(c.phone(), field + "phone"), isPrimary));
        }
        if (primaries != 1) throw DistributorException.invalid("contacts", "Mark exactly one contact as the main contact");
        Set<String> emails = new HashSet<>();
        for (ContactView c : out) {
            if (!emails.add(c.email().toLowerCase(Locale.ROOT))) throw DistributorException.invalid("contacts", "Each contact needs their own email");
        }
        return out;
    }

    private List<AddressView> addresses(UUID companyId, List<AddressInput> input, List<AddressView> current) {
        if (input.size() > 10) throw DistributorException.invalid("addresses", "Keep up to 10 addresses");
        Set<String> known = current.stream().map(AddressView::id).collect(Collectors.toSet());
        List<AddressView> out = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            AddressInput a = input.get(i);
            if (a == null) throw DistributorException.invalid("addresses", "An address is empty");
            String field = "addresses." + i + ".";
            String kind = a.kind() == null ? "" : a.kind().trim().toLowerCase(Locale.ROOT);
            if (!kind.equals("billing") && !kind.equals("delivery")) throw DistributorException.invalid(field + "kind", "Choose billing or delivery");
            String line2 = a.line2() == null ? "" : a.line2().trim();
            if (line2.length() > 120) throw DistributorException.invalid(field + "line2", "Keep the line under 120 characters");
            String id = a.id() != null && known.contains(a.id()) ? a.id() : UUID.randomUUID().toString();
            out.add(new AddressView(id, kind, text(a.line1(), 1, 120, field + "line1"), line2, text(a.city(), 1, 60, field + "city"),
                    territoryCountry(companyId, a.country(), field + "country")));
        }
        return out;
    }

    private void requireUnique(List<DistributorReseller> network, UUID self, String company, List<String> emails) {
        Set<String> wanted = emails.stream().filter(e -> e != null).map(e -> e.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        for (DistributorReseller other : network) {
            if (other.getId().equals(self)) continue;
            boolean sameName = other.getCompanyName().trim().equalsIgnoreCase(company.trim());
            boolean sameEmail = contacts(other).stream().anyMatch(c -> c.email() != null && wanted.contains(c.email().toLowerCase(Locale.ROOT)));
            if (sameName || sameEmail) {
                throw DistributorException.conflict("reseller_exists", "A reseller with this company name or contact email is already in your network");
            }
        }
    }

    private UUID activeManager(UUID companyId, String memberId) {
        UUID id = ProgrammeInput.uuid(memberId);
        if (id == null) throw DistributorException.notFound("member_not_found", "Choose an account manager from your team");
        DistributorMember member = members.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> DistributorException.notFound("member_not_found", "Choose an account manager from your team"));
        if (member.getStatus() != DistributorMember.Status.ACTIVE) {
            throw DistributorException.notFound("member_not_found", "Choose an active team member as account manager");
        }
        return member.getId();
    }

    private String territoryCountry(UUID companyId, String value, String field) {
        String code = com.buyology.ecommerce.distributor.programme.Territory.alpha2(value);
        if (code == null) throw DistributorException.invalid(field, "Choose a country");
        if (!territory.of(companyId).contains(code)) {
            throw DistributorException.badRequest("territory_invalid", "That country is outside your territory").with("field", field);
        }
        return code;
    }

    private void sendInvite(UUID companyId, DistributorReseller reseller, String contactName, String email) {
        DistributorCompany company = companies.get(companyId);
        DistributorMember manager = members.findByIdAndCompanyId(reseller.getAccountManagerId(), companyId).orElse(null);
        mailer.resellerInvite(email, contactName, company.getName(), manager == null ? company.getContactName() : manager.getName(),
                manager == null ? company.getContactEmail() : manager.getEmail(), company.getContactPhone());
    }

    static String text(String value, int min, int max, String field) {
        return ProgrammeInput.text(value, min, max, field);
    }

    static String email(String value, String field) {
        return ProgrammeInput.email(value, field);
    }

    static String phone(String value, String field) {
        return ProgrammeInput.phone(value, field);
    }

    private static String reason(ReasonInput input) {
        String reason = input == null || input.reason() == null ? "" : input.reason().trim();
        if (reason.length() < 5 || reason.length() > 500) throw DistributorException.badRequest("reason_required", "Give a reason (5 to 500 characters)");
        return reason;
    }

    private static DistributorException priceLevelsInvalid() {
        return DistributorException.badRequest("price_levels_invalid",
                "Send the three price levels, each with a discount from 0 to 90 percent (two decimals at most)");
    }
}
