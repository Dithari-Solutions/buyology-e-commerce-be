package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.target.TargetDtos.TierView;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The programme settings the dashboards show (the distributor dashboard's {@code programme/config.ts} values). */
public record ProgrammeConfigView(String currency, List<TierView> rebateTiers, BigDecimal mdfAccrualPercent, int mdfMaxProofs,
                                  int documentExpiryWarningDays, Map<String, Integer> supportResponseHours,
                                  int supportReopenDays, int supportMaxAttachments, int leadResponseHours,
                                  int leadDueSoonHours, int sellOutDueDay, int sellOutCorrectionDays,
                                  int sellOutReminderDays) {

    public static ProgrammeConfigView of(ProgrammeProperties props, String currency) {
        Map<String, Integer> hours = new LinkedHashMap<>();
        props.supportHours().forEach((priority, h) -> hours.put(priority.name().toLowerCase(java.util.Locale.ROOT), h));
        return new ProgrammeConfigView(currency, props.rebateTierList().stream().map(TierView::of).toList(),
                ProgrammeInput.plain(props.getMdfAccrualPercent()), ProgrammeProperties.MDF_MAX_PROOFS,
                props.getDocumentExpiryWarningDays(), hours, props.getSupportReopenDays(),
                ProgrammeProperties.SUPPORT_MAX_ATTACHMENTS, props.getLeadResponseHours(), props.getLeadDueSoonHours(),
                props.safeSellOutDueDay(), props.getSellOutCorrectionDays(), props.getSellOutReminderDays());
    }
}
