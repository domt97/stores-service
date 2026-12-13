package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.UUID;

/** The member after the call: REMOVED and its version. */
public record RemovedMemberResponse(UUID memberId, String status, long version) {
}
