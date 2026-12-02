package com.buyology.ecommerce.distributor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * The owner's policy decisions for distributor commerce ({@code distributor.policy.*}), each a setting with a
 * default so it can change without a release. Wired in application-prod.properties as
 * {@code DISTRIBUTOR_UNPAID_CANCEL_DAYS}, {@code DISTRIBUTOR_OVERPAYMENT_TO_CREDIT},
 * {@code DISTRIBUTOR_BUYER_CAN_SUBMIT_PROOF}, {@code DISTRIBUTOR_RETURN_WINDOW_DAYS} and
 * {@code DISTRIBUTOR_RETURN_DEFECT_DAYS}.
 */
@Component
@ConfigurationProperties(prefix = "distributor.policy")
public class DistributorPolicyProperties {

    /** Days after which an unpaid bank-transfer order is cancelled automatically; 0 = never. */
    private int unpaidCancelDays = 14;

    /** Days before that cancellation the team is reminded once. */
    private int unpaidReminderDaysBefore = 3;

    /** Money received beyond what the invoices owed becomes a credit note (else it is only reported). */
    private boolean overpaymentToCredit = true;

    /** Buyers may upload bank-transfer proofs and submit transfers (owners and finance always may). */
    private boolean buyerCanSubmitProof = false;

    /** Days after delivery an arrival problem (dead on arrival, damaged, wrong item) can be returned. */
    private int returnWindowDays = 14;

    /** Days after delivery a defect can be returned. */
    private int defectReturnDays = 365;

    public int getUnpaidCancelDays() { return Math.max(0, unpaidCancelDays); }
    public void setUnpaidCancelDays(int unpaidCancelDays) { this.unpaidCancelDays = unpaidCancelDays; }
    public int getUnpaidReminderDaysBefore() { return Math.max(0, unpaidReminderDaysBefore); }
    public void setUnpaidReminderDaysBefore(int unpaidReminderDaysBefore) { this.unpaidReminderDaysBefore = unpaidReminderDaysBefore; }
    public boolean isOverpaymentToCredit() { return overpaymentToCredit; }
    public void setOverpaymentToCredit(boolean overpaymentToCredit) { this.overpaymentToCredit = overpaymentToCredit; }
    public boolean isBuyerCanSubmitProof() { return buyerCanSubmitProof; }
    public void setBuyerCanSubmitProof(boolean buyerCanSubmitProof) { this.buyerCanSubmitProof = buyerCanSubmitProof; }
    public int getReturnWindowDays() { return returnWindowDays <= 0 ? 14 : returnWindowDays; }
    public void setReturnWindowDays(int returnWindowDays) { this.returnWindowDays = returnWindowDays; }
    public int getDefectReturnDays() { return defectReturnDays <= 0 ? 365 : defectReturnDays; }
    public void setDefectReturnDays(int defectReturnDays) { this.defectReturnDays = defectReturnDays; }
}
