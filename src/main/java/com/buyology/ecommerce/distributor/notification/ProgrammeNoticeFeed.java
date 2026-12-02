package com.buyology.ecommerce.distributor.notification;

import com.buyology.ecommerce.distributor.programme.notice.DistributorNotice;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Puts the programme's notices (leads, sell-out, rebates, MDF, documents, resellers, support) in the team's in-app
 * feed. {@code ProgrammeNotices} publishes them after the change has committed; {@link DistributorNotifier#deliver}
 * runs in a transaction of its own and never throws, so a feed problem cannot undo or fail the change.
 */
@Component
public class ProgrammeNoticeFeed {

    private final DistributorNotifier notifier;

    public ProgrammeNoticeFeed(DistributorNotifier notifier) {
        this.notifier = notifier;
    }

    @EventListener
    public void on(DistributorNotice notice) {
        notifier.deliver(notice.companyId(), notice.roles(), notice.memberIds(), notice.event(), notice.params(),
                notice.href());
    }
}
