package com.buyology.ecommerce.distributor.company.service;

import com.buyology.ecommerce.common.utils.CountryCodeUtil;
import com.buyology.ecommerce.common.utils.EmailValidation;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AccountView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AddressInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.AdminMemberUpdate;
import com.buyology.ecommerce.distributor.company.CompanyDtos.ApplicationView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.CompanyInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.CompanyView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.CreditTermsView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.ProfileInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.SessionView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.StatusEventView;
import com.buyology.ecommerce.distributor.company.CompanyDtos.StoreOption;
import com.buyology.ecommerce.distributor.company.CompanyDtos.StoreRef;
import com.buyology.ecommerce.distributor.company.CompanyDtos.StoreSummary;
import com.buyology.ecommerce.distributor.company.CompanyDtos.TeamMemberView;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.enums.StoreStatus;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Distributor companies for Dithari staff, and the account and session a distributor member sees. */
@Service
public class DistributorCompanyService {

    private final DistributorCompanyRepository companies;
    private final DistributorMemberRepository members;
    private final CountryRepository countries;
    private final StoreRepository stores;
    private final DistributorInvoiceRepository invoices;
    private final DistributorTeamService team;
    private final DistributorAudit audit;
    private final DistributorProperties props;
    private final com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy;
    private final com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer commerceMailer;

    public DistributorCompanyService(DistributorCompanyRepository companies, DistributorMemberRepository members,
                                     CountryRepository countries, StoreRepository stores,
                                     DistributorInvoiceRepository invoices, DistributorTeamService team,
                                     DistributorAudit audit, DistributorProperties props,
                                     com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy,
                                     com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer commerceMailer) {
        this.policy = policy;
        this.commerceMailer = commerceMailer;
        this.companies = companies;
        this.members = members;
        this.countries = countries;
        this.stores = stores;
        this.invoices = invoices;
        this.team = team;
        this.audit = audit;
        this.props = props;
    }

    // ── distributor side ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SessionView session(DistributorPrincipal principal) {
        DistributorCompany company = companies.findById(principal.companyId()).orElseThrow(DistributorException::notFound);
        List<DistributorMember> team = members.findByCompanyIdOrderByCreatedAtAsc(company.getId());
        DistributorMember me = team.stream().filter(m -> m.getId().equals(principal.memberId())).findFirst()
                .orElseThrow(DistributorException::forbidden);
        List<String> permissions = new java.util.ArrayList<>(DistributorAction.allowedFor(me.getRole()));
        if (me.getRole() == DistributorMember.Role.BUYER && policy != null && policy.isBuyerCanSubmitProof()) {
            // The owner's policy lets buyers send bank-transfer proofs (DISTRIBUTOR_BUYER_CAN_SUBMIT_PROOF).
            permissions.add(DistributorAction.BANK_TRANSFERS_SUBMIT.api());
        }
        return new SessionView(account(company, team), TeamMemberView.of(me), team.stream().map(TeamMemberView::of).toList(),
                permissions);
    }

    /**
     * The owner edits the company's contact details, billing address and delivery notes. The legal name, tax ID,
     * trade licence and credit terms stay with Dithari (they are not in {@link ProfileInput}). Dithari staff are
     * told which fields changed.
     */
    @Transactional
    public AccountView updateProfile(DistributorPrincipal principal, ProfileInput input) {
        DistributorCompany company = companies.findById(principal.companyId()).orElseThrow(DistributorException::notFound);
        if (input == null) throw DistributorException.invalid("body", "Nothing to change");
        List<String> changed = new java.util.ArrayList<>();
        if (input.contactName() != null) {
            String name = required(input.contactName(), 160, "contactName");
            if (!name.equals(company.getContactName())) changed.add("contact name");
            company.setContactName(name);
        }
        if (input.contactEmail() != null) {
            String email = input.contactEmail().trim();
            if (!EmailValidation.isValid(email) || email.length() > 255) {
                throw DistributorException.invalid("contactEmail", "The contact email is not valid");
            }
            if (!email.equalsIgnoreCase(company.getContactEmail())) changed.add("contact email");
            company.setContactEmail(email);
        }
        if (input.contactPhone() != null) {
            String phone = input.contactPhone().isBlank() ? null : input.contactPhone().trim();
            if (phone != null && !PHONE.matcher(phone).matches()) {
                throw DistributorException.invalid("contactPhone", "The phone number is not valid");
            }
            if (!java.util.Objects.equals(phone, company.getContactPhone())) changed.add("contact phone");
            company.setContactPhone(phone);
        }
        AddressInput address = input.billingAddress();
        if (address != null) {
            company.setAddressLine1(optional(address.line1(), 120, "billingAddress.line1"));
            company.setAddressLine2(optional(address.line2(), 120, "billingAddress.line2"));
            company.setAddressCity(optional(address.city(), 80, "billingAddress.city"));
            company.setAddressRegion(optional(address.region(), 80, "billingAddress.region"));
            company.setAddressPostalCode(optional(address.postalCode(), 20, "billingAddress.postalCode"));
            company.setAddressCountry(optional(address.country(), 80, "billingAddress.country"));
            changed.add("billing address");
        }
        if (input.deliveryNotes() != null) {
            company.setDeliveryNotes(optional(input.deliveryNotes(), 500, "deliveryNotes"));
            changed.add("delivery notes");
        }
        if (changed.isEmpty()) return account(company.getId());
        companies.save(company);
        audit.success("DISTRIBUTOR_COMPANY_PROFILE", DistributorAudit.COMPANY, company.getId(), "count", changed.size());
        if (commerceMailer != null) commerceMailer.staffProfileChanged(company.getName(), changed);
        return account(company.getId());
    }

    private static final java.util.regex.Pattern PHONE = java.util.regex.Pattern.compile("^\\+?[0-9 ()-]{7,20}$");

    @Transactional(readOnly = true)
    public AccountView account(UUID companyId) {
        DistributorCompany company = companies.findById(companyId).orElseThrow(DistributorException::notFound);
        return account(company, members.findByCompanyIdOrderByCreatedAtAsc(companyId));
    }

    private AccountView account(DistributorCompany company, List<DistributorMember> team) {
        Country country = countries.findById(company.getCountryId()).orElse(null);
        Store store = company.getStoreId() == null ? null : stores.findByIdAndDeletedAtIsNull(company.getStoreId()).orElse(null);
        DistributorMember owner = team.stream().filter(m -> m.getRole() == DistributorMember.Role.OWNER)
                .filter(m -> m.getStatus() != DistributorMember.Status.DISABLED).findFirst().orElse(null);
        ApplicationView application = new ApplicationView(company.getName(), company.getTradeLicenseNumber(),
                company.getTradeLicenseExpiry() == null ? null : company.getTradeLicenseExpiry().toString(), company.getTaxId(),
                owner == null ? null : owner.getName(), owner == null ? null : owner.getEmail(), null,
                company.getContactName(), company.getContactEmail(), company.getContactPhone(), address(company));
        int termDays = company.getPaymentTermDays() == null ? 30 : company.getPaymentTermDays();
        return new AccountView(company.getId(), application, "approved", null,
                List.of(new StatusEventView("approved", company.getCreatedAt())), List.of(), "standard", List.of(),
                new CreditTermsView("net" + termDays, termDays, Money.of(company.getCreditLimit())),
                country == null ? null : country.getCode(), country == null ? null : country.getName(), company.getCurrency(),
                store == null ? null : new StoreRef(store.getId(), store.getName(), store.getSlug(),
                        country == null ? null : country.getCode(), country == null ? null : country.getCurrency()),
                company.getStatus().name().toLowerCase(Locale.ROOT), company.getDeliveryNotes());
    }

    // ── admin side ───────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<CompanyView> list(String status, String countryCode, String q) {
        DistributorCompany.Status statusFilter = parseStatus(status, true);
        Country country = countryCode == null || countryCode.isBlank() ? null : country(countryCode);
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<DistributorCompany> list = companies.findAllByOrderByNameAsc().stream()
                .filter(c -> statusFilter == null || c.getStatus() == statusFilter)
                .filter(c -> country == null || country.getId().equals(c.getCountryId()))
                .filter(c -> needle.isEmpty() || c.getName().toLowerCase(Locale.ROOT).contains(needle)
                        || c.getContactEmail().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        return views(list, false);
    }

    @Transactional(readOnly = true)
    public CompanyView get(UUID id) {
        return views(List.of(companies.findById(id).orElseThrow(DistributorException::notFound)), true).get(0);
    }

    @Transactional
    public CompanyView create(CompanyInput input, UUID adminId) {
        if (input == null) throw DistributorException.invalid("body", "A company is required");
        DistributorCompany company = new DistributorCompany();
        company.setCreatedBy(adminId);
        company.setCurrency(props.getCurrency());
        String name = required(input.name(), 200, "name");
        if (companies.existsByNameIgnoreCase(name)) {
            throw DistributorException.conflict("company_exists", "A distributor with this name already exists");
        }
        company.setName(name);
        Country country = country(input.countryCode());
        company.setCountryId(country.getId());
        company.setStoreId(input.storeId() != null ? store(input.storeId(), country).getId() : onlyStoreOf(country));
        applyDetails(company, input, true);
        company.setStatus(DistributorCompany.Status.ACTIVE);
        if (input.owner() == null) throw DistributorException.invalid("owner", "The owner's name and email are required");
        DistributorCompany saved = companies.save(company);
        team.invite(saved.getId(), input.owner().name(), input.owner().email(), DistributorMember.Role.OWNER.api(), adminId);
        audit.success("DISTRIBUTOR_COMPANY_CREATE", DistributorAudit.COMPANY, saved.getId(), "country", country.getCode());
        return get(saved.getId());
    }

    @Transactional
    public CompanyView update(UUID id, CompanyInput input) {
        DistributorCompany company = companies.findById(id).orElseThrow(DistributorException::notFound);
        if (input == null) throw DistributorException.invalid("body", "Nothing to change");
        if (input.name() != null) {
            String name = required(input.name(), 200, "name");
            if (!name.equalsIgnoreCase(company.getName()) && companies.existsByNameIgnoreCase(name)) {
                throw DistributorException.conflict("company_exists", "A distributor with this name already exists");
            }
            company.setName(name);
        }
        Country country = countries.findById(company.getCountryId()).orElseThrow(DistributorException::notFound);
        if (input.countryCode() != null) {
            country = country(input.countryCode());
            company.setCountryId(country.getId());
        }
        if (Boolean.TRUE.equals(input.clearStore())) {
            company.setStoreId(null);
        } else if (input.storeId() != null) {
            company.setStoreId(store(input.storeId(), country).getId());
        }
        applyDetails(company, input, false);
        String from = company.getStatus().name().toLowerCase(Locale.ROOT);
        if (input.status() != null) company.setStatus(parseStatus(input.status(), false));
        companies.save(company);
        audit.success("DISTRIBUTOR_COMPANY_UPDATE", DistributorAudit.COMPANY, company.getId(),
                "from", from, "to", company.getStatus().name().toLowerCase(Locale.ROOT),
                "creditLimit", company.getCreditLimit(), "termDays", company.getPaymentTermDays());
        return get(company.getId());
    }

    @Transactional
    public TeamMemberView adminUpdateMember(UUID companyId, UUID memberId, AdminMemberUpdate update, UUID adminId) {
        if (update == null) throw DistributorException.invalid("body", "Nothing to change");
        TeamMemberView result = null;
        if (update.role() != null) result = team.changeRole(companyId, memberId, update.role());
        if (Boolean.TRUE.equals(update.clearApprovalLimit())) result = team.setApprovalLimit(companyId, memberId, null);
        else if (update.approvalLimit() != null) result = team.setApprovalLimit(companyId, memberId, update.approvalLimit());
        if (update.status() != null) {
            switch (update.status().trim().toLowerCase(Locale.ROOT)) {
                case "disabled" -> {
                    team.remove(companyId, memberId, null);
                    result = null;
                }
                case "active" -> result = team.reactivate(companyId, memberId, adminId);
                default -> throw DistributorException.invalid("status", "status must be active or disabled");
            }
        }
        if (result == null) {
            result = TeamMemberView.of(members.findByIdAndCompanyId(memberId, companyId)
                    .orElseThrow(() -> DistributorException.notFound("member_not_found", "Team member not found")));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<StoreOption> stores(String countryCode) {
        Country country = countryCode == null || countryCode.isBlank() ? null : country(countryCode);
        Map<UUID, Country> byId = countries.findAll().stream().collect(Collectors.toMap(Country::getId, Function.identity()));
        List<Store> list = country == null ? stores.findAllByDeletedAtIsNull()
                : stores.findAllByCountryIdAndDeletedAtIsNull(country.getId());
        return list.stream().map(s -> {
            Country c = s.getCountry() == null ? null : byId.get(s.getCountry().getId());
            return new StoreOption(s.getId(), s.getName(), s.getSlug(), c == null ? null : c.getCode(),
                    s.getStatus() == null ? null : s.getStatus().name().toLowerCase(Locale.ROOT));
        }).toList();
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private void applyDetails(DistributorCompany company, CompanyInput input, boolean creating) {
        if (creating || input.contactName() != null) company.setContactName(required(input.contactName(), 160, "contactName"));
        if (creating || input.contactEmail() != null) {
            String email = input.contactEmail() == null ? "" : input.contactEmail().trim();
            if (!EmailValidation.isValid(email) || email.length() > 255) throw DistributorException.invalid("contactEmail", "The contact email is not valid");
            company.setContactEmail(email);
        }
        if (input.contactPhone() != null) company.setContactPhone(optional(input.contactPhone(), 40, "contactPhone"));
        if (input.tradeLicenseNumber() != null) company.setTradeLicenseNumber(optional(input.tradeLicenseNumber(), 80, "tradeLicenseNumber"));
        if (input.tradeLicenseExpiry() != null) company.setTradeLicenseExpiry(input.tradeLicenseExpiry());
        if (input.taxId() != null) company.setTaxId(optional(input.taxId(), 80, "taxId"));
        if (input.erpCustomer() != null) company.setErpCustomer(optional(input.erpCustomer(), 140, "erpCustomer"));
        AddressInput address = input.address();
        if (address != null) {
            company.setAddressLine1(optional(address.line1(), 120, "address.line1"));
            company.setAddressLine2(optional(address.line2(), 120, "address.line2"));
            company.setAddressCity(optional(address.city(), 80, "address.city"));
            company.setAddressRegion(optional(address.region(), 80, "address.region"));
            company.setAddressPostalCode(optional(address.postalCode(), 20, "address.postalCode"));
            company.setAddressCountry(optional(address.country(), 80, "address.country"));
        }
        if (input.creditLimit() != null) {
            if (input.creditLimit().signum() < 0 || input.creditLimit().compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(input.creditLimit())) {
                throw DistributorException.invalid("creditLimit", "The credit limit must be between 0 and 10,000,000");
            }
            company.setCreditLimit(Money.of(input.creditLimit()));
        } else if (creating) {
            company.setCreditLimit(Money.ZERO);
        }
        if (input.paymentTermDays() != null) {
            if (input.paymentTermDays() < 0 || input.paymentTermDays() > 180) {
                throw DistributorException.invalid("paymentTermDays", "Payment terms are 0 to 180 days");
            }
            company.setPaymentTermDays(input.paymentTermDays());
        } else if (creating) {
            company.setPaymentTermDays(30);
        }
    }

    private Country country(String code) {
        String normalized = CountryCodeUtil.catalogCode(code);
        if (normalized == null) throw DistributorException.badRequest("country_not_found", "Choose the distributor's country");
        return countries.findByCode(normalized)
                .orElseThrow(() -> DistributorException.badRequest("country_not_found", "Unknown country " + normalized));
    }

    private Store store(UUID storeId, Country country) {
        Store store = stores.findByIdAndDeletedAtIsNull(storeId)
                .orElseThrow(() -> DistributorException.badRequest("store_not_found", "That store was not found"));
        if (store.getCountry() == null || !country.getId().equals(store.getCountry().getId())) {
            throw DistributorException.badRequest("store_not_found", "The store is not in the distributor's country");
        }
        return store;
    }

    /** The one active store of a country, when there is exactly one. */
    private UUID onlyStoreOf(Country country) {
        List<Store> active = stores.findAllByCountryIdAndDeletedAtIsNull(country.getId()).stream()
                .filter(s -> s.getStatus() == StoreStatus.ACTIVE).toList();
        return active.size() == 1 ? active.get(0).getId() : null;
    }

    private List<CompanyView> views(List<DistributorCompany> list, boolean withMembers) {
        if (list.isEmpty()) return List.of();
        Map<UUID, Country> countryById = countries.findAllById(list.stream().map(DistributorCompany::getCountryId).distinct().toList())
                .stream().collect(Collectors.toMap(Country::getId, Function.identity()));
        Instant now = Instant.now();
        return list.stream().map(company -> {
            Country country = countryById.get(company.getCountryId());
            Store store = company.getStoreId() == null ? null : stores.findByIdAndDeletedAtIsNull(company.getStoreId()).orElse(null);
            List<DistributorInvoice> open = invoices.findByCompanyIdAndStatus(company.getId(), DistributorInvoice.Status.OPEN);
            BigDecimal openBalance = open.stream().map(DistributorInvoice::balance).reduce(Money.ZERO, BigDecimal::add);
            BigDecimal overdue = open.stream().filter(i -> DistributorInvoiceService.daysOverdue(i, now) > 0)
                    .map(DistributorInvoice::balance).reduce(Money.ZERO, BigDecimal::add);
            List<TeamMemberView> memberViews = withMembers
                    ? members.findByCompanyIdOrderByCreatedAtAsc(company.getId()).stream().map(TeamMemberView::of).toList()
                    : null;
            long memberCount = withMembers ? memberViews.size() : members.countByCompanyId(company.getId());
            return new CompanyView(company.getId(), company.getName(), company.getStatus().name().toLowerCase(Locale.ROOT),
                    country == null ? null : country.getCode(), country == null ? null : country.getName(),
                    store == null ? null : new StoreSummary(store.getId(), store.getName(), store.getSlug()),
                    company.getTradeLicenseNumber(), company.getTradeLicenseExpiry(), company.getTaxId(),
                    company.getContactName(), company.getContactEmail(), company.getContactPhone(), address(company),
                    Money.of(company.getCreditLimit()), company.getPaymentTermDays() == null ? 30 : company.getPaymentTermDays(),
                    company.getCurrency(), company.getErpCustomer(), company.getCreatedAt(), company.getUpdatedAt(),
                    memberViews, memberCount, Money.of(openBalance), Money.of(overdue), company.getDeliveryNotes());
        }).toList();
    }

    private static AddressView address(DistributorCompany c) {
        return new AddressView(c.getAddressLine1(), c.getAddressLine2(), c.getAddressCity(), c.getAddressRegion(),
                c.getAddressPostalCode(), c.getAddressCountry());
    }

    private static DistributorCompany.Status parseStatus(String status, boolean optional) {
        if (status == null || status.isBlank()) {
            if (optional) return null;
            throw DistributorException.invalid("status", "status must be active or suspended");
        }
        return switch (status.trim().toLowerCase(Locale.ROOT)) {
            case "active" -> DistributorCompany.Status.ACTIVE;
            case "suspended" -> DistributorCompany.Status.SUSPENDED;
            default -> throw DistributorException.invalid("status", "status must be active or suspended");
        };
    }

    private static String required(String value, int max, String field) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > max) throw DistributorException.invalid(field, field + " is required");
        return trimmed;
    }

    private static String optional(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > max) throw DistributorException.invalid(field, field + " is too long");
        return trimmed;
    }
}
