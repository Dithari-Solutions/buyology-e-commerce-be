package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the reseller endpoints, after the dashboard's {@code resellers/types.ts}. */
public final class ResellerDtos {

    private ResellerDtos() {
    }

    public record PriceLevelView(String id, BigDecimal discountPercent) {}

    public record ResellerConfigView(List<PriceLevelView> priceLevels, List<String> territory, String currency) {}

    public record PriceLevelsInput(List<PriceLevelView> priceLevels) {}

    public record ManagerView(UUID id, String name) {}

    /** Also the stored form of a contact (contacts_json). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ContactView(String id, String name, String title, String email, String phone, boolean primary) {}

    /** Also the stored form of an address (addresses_json). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AddressView(String id, String kind, String line1, String line2, String city, String country) {}

    public record NoteView(UUID id, Instant at, String authorName, String text) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventView(UUID id, Instant at, String kind, String by, String reason, String from, String to, String leadId) {}

    public record InviteView(String email, Instant sentAt, Instant lastSentAt, int sendCount) {}

    public record SuspensionView(Instant at, String by, String reason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ResellerView(UUID id, String company, String city, String country, String status, String priceLevel,
                               UUID accountManagerId, List<ContactView> contacts, List<AddressView> addresses,
                               List<NoteView> notes, List<EventView> history, Instant createdAt, InviteView invite,
                               Instant joinedAt, SuspensionView suspension, Instant lastOrderAt, String lastPurchasePeriod,
                               String leadId) {}

    public record StatsView(int year, long units, BigDecimal value) {}

    public record ResellerRowView(@JsonUnwrapped ResellerView reseller, String accountManagerName, ContactView primaryContact,
                                  StatsView stats) {}

    public record MonthView(String period, long units, BigDecimal value) {}

    public record TopProductView(String sku, String name, long units, BigDecimal value) {}

    public record ResellerDetailView(@JsonUnwrapped ResellerView reseller, String accountManagerName, ContactView primaryContact,
                                     StatsView stats, List<MonthView> months, List<TopProductView> topProducts) {}

    /** The staff view; the distributor is {@code distributor}, since {@code company} is the reseller's own name. */
    public record AdminResellerView(@JsonUnwrapped ResellerView reseller, String accountManagerName, ContactView primaryContact,
                                    StatsView stats, CompanyRef distributor) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    public record InviteInput(String company, String contactName, String email, String phone, String city, String country,
                              String priceLevel, String accountManagerId) {}

    public record ContactInput(String id, String name, String title, String email, String phone, Boolean primary) {}

    public record AddressInput(String id, String kind, String line1, String line2, String city, String country) {}

    public record ResellerUpdate(String company, String city, String country, String accountManagerId,
                                 List<ContactInput> contacts, List<AddressInput> addresses) {}

    public record LevelInput(String level, String reason) {}

    public record ReasonInput(String reason) {}

    public record NoteInput(String text) {}

    // ── network summary ──────────────────────────────────────────────────────────

    public record ResellerCounts(long active, long suspended, long invitesPending) {}
}
