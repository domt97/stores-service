package com.dotran.oms.store.application.dto.member;

import java.util.List;
import java.util.UUID;

/** A member as the list and the edit return it; {@code userId} is the IdP subject (not PII, BR-USR-07), never logged. */
public record MemberDto(UUID memberId, String userId, String role, List<UUID> storeIds, String status, long version) {
}
