package com.dotran.oms.store.application.dto.member;

import java.util.UUID;

/** The member after a removal: REMOVED and its version. */
public record RemovedMemberDto(UUID memberId, String status, long version) {
}
