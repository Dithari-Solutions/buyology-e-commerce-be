package com.buyology.ecommerce.distributor.config;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The owner's commerce policies, for the dashboard's policy texts (deadlines, account credit, who may pay). */
@RestController
@RequestMapping("/api/distributor/policies")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorPolicyController {

    public record PoliciesView(int unpaidCancelDays, int unpaidReminderDaysBefore, boolean overpaymentToCredit,
                               boolean buyerCanSubmitProof, int bankTransferDueDays, int cardOrderExpiryHours,
                               int returnWindowDays, int defectReturnDays) {}

    private final DistributorAccess access;
    private final DistributorPolicyProperties policy;
    private final DistributorProperties props;

    public DistributorPolicyController(DistributorAccess access, DistributorPolicyProperties policy,
                                       DistributorProperties props) {
        this.access = access;
        this.policy = policy;
        this.props = props;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PoliciesView>> policies() {
        access.require(DistributorAction.PROFILE_VIEW);
        int days = policy.getUnpaidCancelDays();
        return ApiResponse.success(new PoliciesView(days, days <= 0 ? 0 : Math.min(policy.getUnpaidReminderDaysBefore(), days - 1),
                policy.isOverpaymentToCredit(), policy.isBuyerCanSubmitProof(), props.getBankTransferDueDays(),
                props.getCardOrderExpiryHours(), policy.getReturnWindowDays(), policy.getDefectReturnDays()), "Policies");
    }
}
