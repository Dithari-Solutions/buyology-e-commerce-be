package com.buyology.ecommerce.distributor.common;

import com.buyology.ecommerce.common.audit.AuditDetails;
import com.buyology.ecommerce.common.audit.AuditService;
import org.springframework.stereotype.Component;

/**
 * Every distributor write goes through here into the shared audit log. Details are ids, statuses,
 * roles and amounts only: never an email, a phone number or free text someone typed.
 */
@Component
public class DistributorAudit {

    public static final String COMPANY = "DistributorCompany";
    public static final String MEMBER = "DistributorMember";
    public static final String WAREHOUSE = "DistributorWarehouse";
    public static final String CATALOG_ITEM = "DistributorCatalogItem";
    public static final String CATALOG_SYNC = "DistributorCatalogSync";
    public static final String PACKAGE = "DistributorPackage";
    public static final String ORDER = "DistributorOrder";
    public static final String APPROVAL = "DistributorApprovalRequest";
    public static final String INVOICE = "DistributorInvoice";
    public static final String BANK_TRANSFER = "DistributorBankTransfer";
    public static final String FILE = "DistributorFile";
    public static final String PAYMENT_INTENT = "DistributorPaymentIntent";
    public static final String STORE_LISTING = "StoreProduct";

    private final AuditService auditService;

    public DistributorAudit(AuditService auditService) {
        this.auditService = auditService;
    }

    /** A successful change. {@code pairs} are key/value detail pairs; null values are left out. */
    public void success(String action, String entityType, Object entityId, Object... pairs) {
        auditService.logSuccess(action, entityType, entityId == null ? null : entityId.toString(),
                pairs.length == 0 ? null : AuditDetails.of(pairs));
    }

    /** A refused or failed attempt worth keeping, such as a bad webhook signature. */
    public void failure(String action, String entityType, Object entityId, String reason) {
        auditService.logFailure(action, entityType, entityId == null ? null : entityId.toString(), reason);
    }
}
