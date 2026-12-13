package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.List;
import java.util.UUID;

/** A member: {@code userId} is the IdP subject; {@code storeIds} empty for the OWNER (it holds all stores). */
public record MemberResponse(UUID memberId, String userId, String role, List<UUID> storeIds, String status,
                             long version) {
}
