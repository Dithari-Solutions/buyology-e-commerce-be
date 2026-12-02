package com.buyology.ecommerce.distributor.programme.notice;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * An in-app notification for a distributor's team, published as a Spring application event after the change it
 * describes has committed. {@code event}, {@code params} and {@code href} follow the distributor dashboard's
 * {@code notifications/types.ts} and its message templates ("lead_assigned" with company and hours, ...).
 *
 * <p>Recipients: every active member of {@code companyId} holding one of {@code roles}, plus {@code memberIds}.
 * {@code notification.ProgrammeNoticeFeed} listens for this event and puts it in each recipient's in-app feed.
 */
public record DistributorNotice(UUID companyId, Set<DistributorMember.Role> roles, Set<UUID> memberIds, String event,
                                Map<String, Object> params, String href) {
}
