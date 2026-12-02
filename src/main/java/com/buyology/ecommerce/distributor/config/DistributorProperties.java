package com.buyology.ecommerce.distributor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Settings for the distributor programme ({@code distributor.*}).
 *
 * <p>Everything that reaches outside the platform is off by default: the ERPNext catalog sync, the
 * ERPNext Sales Order push and (in {@link StripeProperties}) card payments. Blank bank details make the
 * dashboard show its "test details" notice instead of an account to pay into.
 */
@Component
@ConfigurationProperties(prefix = "distributor")
public class DistributorProperties {

    /** The distributor dashboard's address, for the links in invite emails. */
    private String dashboardBaseUrl = "https://distributor.dithari.com";

    /** The currency distributors buy in. ERPNext prices in another currency are ignored. */
    private String currency = "USD";

    /** VAT on goods and delivery, in percent (5 = 5%). */
    private BigDecimal vatRatePercent = new BigDecimal("5");

    /** Days a bank transfer order's invoice gives to pay. */
    private int bankTransferDueDays = 7;

    /** Hours an unpaid card order is held before it is cancelled and its stock released. 0 = never. */
    private int cardOrderExpiryHours = 48;

    /** Hours an invite link stays valid. */
    private int inviteTtlHours = 72;

    /** Dithari staff addresses told about new bank transfers and approval-free orders. */
    private List<String> notifyEmails = new ArrayList<>();

    private final Erp erp = new Erp();
    private final Bank bank = new Bank();
    private final Delivery delivery = new Delivery();

    public static class Erp {
        /** Pull the ERPNext Item list into the distributor catalog on a schedule (needs erpnext.enabled too). */
        private boolean catalogSyncEnabled = false;
        /** The ERPNext Price List distributor prices come from. */
        private String priceList = "Distributor Price";
        /** ERPNext warehouses whose stock distributors may buy. Empty = every warehouse. */
        private List<String> warehouses = new ArrayList<>();
        /** Push placed distributor orders to ERPNext as Sales Orders (needs erpnext.enabled too). */
        private boolean syncOrders = false;
        /** Submit those Sales Orders (docstatus 1) instead of leaving drafts for review. */
        private boolean submitSalesOrders = false;
        /**
         * Fall back to the Item's standard_rate when it has no price on {@link #priceList}. Off by default:
         * standard_rate is in ERPNext's company currency (AED for a UAE company), and taking it as USD would
         * sell at a fraction of the price. Switch it on only when that currency is {@code distributor.currency}.
         */
        private boolean useStandardRate = false;
        /** Milliseconds between scheduled syncs (read by the scheduler; shown on the admin page). */
        private long catalogSyncIntervalMs = 1_800_000;

        public boolean isCatalogSyncEnabled() { return catalogSyncEnabled; }
        public void setCatalogSyncEnabled(boolean catalogSyncEnabled) { this.catalogSyncEnabled = catalogSyncEnabled; }
        public String getPriceList() { return priceList; }
        public void setPriceList(String priceList) { this.priceList = priceList; }
        public List<String> getWarehouses() { return clean(warehouses); }
        public void setWarehouses(List<String> warehouses) { this.warehouses = warehouses; }
        public boolean isSyncOrders() { return syncOrders; }
        public void setSyncOrders(boolean syncOrders) { this.syncOrders = syncOrders; }
        public boolean isSubmitSalesOrders() { return submitSalesOrders; }
        public void setSubmitSalesOrders(boolean submitSalesOrders) { this.submitSalesOrders = submitSalesOrders; }
        public boolean isUseStandardRate() { return useStandardRate; }
        public void setUseStandardRate(boolean useStandardRate) { this.useStandardRate = useStandardRate; }
        public long getCatalogSyncIntervalMs() { return catalogSyncIntervalMs <= 0 ? 1_800_000 : catalogSyncIntervalMs; }
        public void setCatalogSyncIntervalMs(long catalogSyncIntervalMs) { this.catalogSyncIntervalMs = catalogSyncIntervalMs; }
    }

    /** Dithari's receiving account, shown to distributors who pay by bank transfer. */
    public static class Bank {
        private String bankName = "";
        private String accountName = "";
        private String iban = "";
        private String swift = "";
        private String currency = "USD";
        private String bankAddress = "";

        /** True until the owner has entered the real account: the dashboard then warns not to send money. */
        public boolean isTestDetails() {
            return isBlank(bankName) || isBlank(accountName) || isBlank(iban) || isBlank(swift);
        }

        public String getBankName() { return nz(bankName); }
        public void setBankName(String bankName) { this.bankName = bankName; }
        public String getAccountName() { return nz(accountName); }
        public void setAccountName(String accountName) { this.accountName = accountName; }
        public String getIban() { return nz(iban); }
        public void setIban(String iban) { this.iban = iban; }
        public String getSwift() { return nz(swift); }
        public void setSwift(String swift) { this.swift = swift; }
        public String getCurrency() { return isBlank(currency) ? "USD" : currency.trim(); }
        public void setCurrency(String currency) { this.currency = currency; }
        public String getBankAddress() { return nz(bankAddress); }
        public void setBankAddress(String bankAddress) { this.bankAddress = bankAddress; }
    }

    /** Flat delivery fees per order, in {@link #currency}. Collection ("pickup") is free. */
    public static class Delivery {
        private BigDecimal standardFee = new BigDecimal("49");
        private BigDecimal expressFee = new BigDecimal("129");
        private BigDecimal freightFee = new BigDecimal("390");

        public BigDecimal getStandardFee() { return standardFee; }
        public void setStandardFee(BigDecimal standardFee) { this.standardFee = standardFee; }
        public BigDecimal getExpressFee() { return expressFee; }
        public void setExpressFee(BigDecimal expressFee) { this.expressFee = expressFee; }
        public BigDecimal getFreightFee() { return freightFee; }
        public void setFreightFee(BigDecimal freightFee) { this.freightFee = freightFee; }
    }

    private static List<String> clean(List<String> values) {
        if (values == null) return List.of();
        return values.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).distinct().toList();
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    private static String nz(String s) { return s == null ? "" : s.trim(); }

    public String getDashboardBaseUrl() {
        String base = isBlank(dashboardBaseUrl) ? "https://distributor.dithari.com" : dashboardBaseUrl.trim();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }
    public void setDashboardBaseUrl(String dashboardBaseUrl) { this.dashboardBaseUrl = dashboardBaseUrl; }
    public String getCurrency() { return isBlank(currency) ? "USD" : currency.trim().toUpperCase(); }
    public void setCurrency(String currency) { this.currency = currency; }
    public BigDecimal getVatRatePercent() { return vatRatePercent == null ? BigDecimal.ZERO : vatRatePercent; }
    public void setVatRatePercent(BigDecimal vatRatePercent) { this.vatRatePercent = vatRatePercent; }
    public int getBankTransferDueDays() { return Math.max(0, bankTransferDueDays); }
    public void setBankTransferDueDays(int bankTransferDueDays) { this.bankTransferDueDays = bankTransferDueDays; }
    public int getCardOrderExpiryHours() { return Math.max(0, cardOrderExpiryHours); }
    public void setCardOrderExpiryHours(int cardOrderExpiryHours) { this.cardOrderExpiryHours = cardOrderExpiryHours; }
    public int getInviteTtlHours() { return inviteTtlHours <= 0 ? 72 : inviteTtlHours; }
    public void setInviteTtlHours(int inviteTtlHours) { this.inviteTtlHours = inviteTtlHours; }
    public List<String> getNotifyEmails() { return clean(notifyEmails); }
    public void setNotifyEmails(List<String> notifyEmails) { this.notifyEmails = notifyEmails; }
    public Erp getErp() { return erp; }
    public Bank getBank() { return bank; }
    public Delivery getDelivery() { return delivery; }
}
