package com.dotran.oms.store.infrastructure.rest.dto.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;
import java.util.UUID;

/**
 * {@code role} MANAGER or STAFF; {@code storeIds} required, may be empty (the OWNER only, U11), at most 100 distinct;
 * {@code version} the member's version as last read, a JSON integer (409 MEMBER_CHANGED when it moved on).
 */
public record EditMemberRequest(String role, List<UUID> storeIds,
                                @JsonDeserialize(using = StrictLongDeserializer.class) Long version) {
}
