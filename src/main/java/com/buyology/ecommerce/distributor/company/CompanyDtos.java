package com.buyology.ecommerce.distributor.company;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the company, team, session and invite endpoints (dashboard {@code src/lib/account/types.ts}). */
public final class CompanyDtos {

    private CompanyDtos() {
    }

    // ── team ─────────────────────────────────────────────────────────────────────

    public record TeamMemberView(UUID id, String name, String email, String role, String status, Instant invitedAt,
                                 Instant lastInviteSentAt, Instant joinedAt, BigDecimal approvalLimit) {

        public static TeamMemberView of(DistributorMember m) {
            return new TeamMemberView(m.getId(), m.getName(), m.getEmail(), m.getRole().api(), m.getStatus().api(),
                    m.getInvitedAt(), m.getLastInviteSentAt(), m.getJoinedAt(),
                    m.getRole() == DistributorMember.Role.BUYER ? m.getApprovalLimit() : null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InviteInput(String name, String email, String role) {}

    public record RoleInput(String role) {}

    public record ApprovalLimitInput(BigDecimal approvalLimit) {}

    /** Admin edit of a member. A null field is left unchanged; {@code clearApprovalLimit} removes the limit. */
    public record AdminMemberUpdate(String role, String status, BigDecimal approvalLimit, Boolean clearApprovalLimit) {}

    // ── account / session ────────────────────────────────────────────────────────

    public record ApplicationView(String companyName, String tradeLicenseNumber, String tradeLicenseExpiry, String taxId,
                                  String ownerName, String ownerEmail, String ownerPhone, String contactName,
                                  String contactEmail, String contactPhone, AddressView address) {}

    public record StatusEventView(String status, Instant at) {}

    public record CreditTermsView(String terms, int termDays, BigDecimal limit) {}

    public record StoreRef(UUID id, String name, String slug, String countryCode, String currency) {}

    public record AccountView(UUID id, ApplicationView application, String status, String statusReason,
                              List<StatusEventView> statusHistory, List<Object> documents, String priceTier,
                              List<Object> contractPrices, CreditTermsView credit, String countryCode, String countryName,
                              String currency, StoreRef store, String accountStatus, String deliveryNotes) {}

    /**
     * What the owner may change on the company (checkpoint 2): contact details, the billing address and delivery
     * notes. A null field is unchanged; "" clears an optional one. The legal name, tax ID, trade licence, country,
     * store and credit terms are not in this record, so a body naming them is refused.
     */
    public record ProfileInput(String contactName, String contactEmail, String contactPhone, AddressInput billingAddress,
                               String deliveryNotes) {}

    public record SessionView(AccountView account, TeamMemberView member, List<TeamMemberView> members,
                              List<String> permissions) {}

    // ── invite link ──────────────────────────────────────────────────────────────

    public record InviteDetails(boolean valid, String email, String name, String companyName, String role, Instant expiresAt) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SetPasswordInput(String token, String password, String confirmedPassword) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SignInInput(String email, String password) {}

    // ── admin: companies ─────────────────────────────────────────────────────────

    public record AddressInput(String line1, String line2, String city, String region, String postalCode, String country) {}

    public record OwnerInput(String name, String email) {}

    /** Create and edit. On edit a null field is left unchanged; {@code clearStore} unlinks the store. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CompanyInput(String name, String countryCode, UUID storeId, Boolean clearStore, String tradeLicenseNumber,
                               LocalDate tradeLicenseExpiry, String taxId, String contactName, String contactEmail,
                               String contactPhone, AddressInput address, BigDecimal creditLimit, Integer paymentTermDays,
                               String erpCustomer, String status, OwnerInput owner) {}

    public record StoreSummary(UUID id, String name, String slug) {}

    public record CompanyView(UUID id, String name, String status, String countryCode, String countryName,
                              StoreSummary store, String tradeLicenseNumber, LocalDate tradeLicenseExpiry, String taxId,
                              String contactName, String contactEmail, String contactPhone, AddressView address,
                              BigDecimal creditLimit, int paymentTermDays, String currency, String erpCustomer,
                              Instant createdAt, Instant updatedAt, List<TeamMemberView> members, long memberCount,
                              BigDecimal openBalance, BigDecimal overdueBalance, String deliveryNotes) {}

    public record StoreOption(UUID id, String name, String slug, String countryCode, String status) {}
}
