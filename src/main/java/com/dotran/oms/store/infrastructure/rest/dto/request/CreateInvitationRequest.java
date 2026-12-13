package com.dotran.oms.store.infrastructure.rest.dto.request;

import java.util.List;
import java.util.UUID;

/** {@code role} MANAGER or STAFF; {@code storeIds} required, may be empty (the OWNER only, U11), at most 100 distinct. */
public record CreateInvitationRequest(String role, List<UUID> storeIds) {
}
