package com.buyology.ecommerce.partnership;

import jakarta.validation.constraints.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.*;

public record PartnershipApplication(
    @NotNull UUID requestId,
    @NotBlank @Size(max=200) String name,
    @NotBlank @Size(max=200) String company,
    @NotBlank @Size(max=200) String cityCountry,
    @NotBlank @Pattern(regexp="(?=.*[0-9])[+()0-9 .-]{5,50}") String phone,
    @NotBlank @Email @Size(max=255) String email,
    @Size(max=500) String website,
    @NotNull @Size(min=19, max=19) Map<String, Boolean> answers,
    @NotBlank String investment,
    @NotEmpty @Size(min=1, max=1) List<@NotBlank String> partnerships,
    @NotBlank @Size(max=2000) String whyBuyology,
    // The honeypot: hidden on the form, so only a bot fills it. Not a validation error, which told the
    // bot exactly what to fix: PartnershipController answers it like a real submission and drops it.
    @Size(max=500) String websiteAddress,
    // Which partner site the form came from: absent for business.buyology.online, "IN" for the
    // India site, which has its own questions, rupee ranges and a Reseller partnership.
    @Pattern(regexp="IN", message="Unknown partner market") String market
) {
    public static final Set<String> ANSWER_KEYS = Set.of("registeredBusiness", "technologySales", "laptopsTablets", "refurbishedTechnology", "customerBase", "storage", "retailLocation", "localFulfilment", "returnsSupport", "onlineChannel", "team", "deployInvestment", "replenishment", "holdInventory", "initialSales", "growthSales", "activeMarketing", "longTerm", "finalDiscussion");
    /**
     * in-business.buyology.online asks about investment readiness and local networking in place of
     * the two monthly sales targets, because partners in India need no sales experience.
     */
    public static final Set<String> ANSWER_KEYS_IN = Set.of("registeredBusiness", "technologySales", "laptopsTablets", "refurbishedTechnology", "customerBase", "storage", "retailLocation", "localFulfilment", "returnsSupport", "onlineChannel", "team", "deployInvestment", "replenishment", "holdInventory", "investmentReadiness", "localNetworking", "activeMarketing", "longTerm", "finalDiscussion");
    public static final Set<String> INVESTMENTS = Set.of("USD 25,000–50,000", "USD 50,000–75,000", "USD 75,000–100,000", "Above USD 100,000", "Investment available subject to final business plan");
    /** Rupee ranges for in-business.buyology.online, starting at ₹3–5 lakh. */
    public static final Set<String> INVESTMENTS_INR = Set.of("₹3–5 lakh", "₹5–10 lakh", "₹10–25 lakh", "₹25–50 lakh", "Above ₹50 lakh", "Investment available subject to final business plan");
    public static final Set<String> PARTNERSHIPS = Set.of("STOCKIST", "STOCKIST_RETAILER", "STOCKIST_DISTRIBUTOR", "FUTURE_TERRITORY");
    /** India adds Reseller, its main partnership, to the same options. */
    public static final Set<String> PARTNERSHIPS_IN = Set.of("RESELLER", "STOCKIST", "STOCKIST_RETAILER", "STOCKIST_DISTRIBUTOR", "FUTURE_TERRITORY");

    private boolean india() { return "IN".equals(market); }

    /** True when the hidden field was filled in, which no person using the form does. */
    @JsonIgnore
    public boolean isHoneypotFilled() { return websiteAddress != null && !websiteAddress.isBlank(); }

    @JsonIgnore
    @AssertTrue(message="All qualification questions require a Yes or No answer")
    public boolean isAnswersComplete() {
        return answers != null && answers.keySet().equals(india() ? ANSWER_KEYS_IN : ANSWER_KEYS) && answers.values().stream().allMatch(Objects::nonNull);
    }
    @JsonIgnore
    @AssertTrue(message="Select a valid investment range")
    public boolean isInvestmentValid() { return investment != null && (india() ? INVESTMENTS_INR : INVESTMENTS).contains(investment); }
    @JsonIgnore
    @AssertTrue(message="Choose exactly one valid partnership")
    public boolean isPartnershipsValid() {
        return partnerships != null && partnerships.size() == 1 && partnerships.get(0) != null && (india() ? PARTNERSHIPS_IN : PARTNERSHIPS).contains(partnerships.get(0));
    }
}
