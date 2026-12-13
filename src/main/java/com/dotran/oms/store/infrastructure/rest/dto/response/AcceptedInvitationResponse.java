package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.List;
import java.util.UUID;

/** The membership the accept created or brought back. */
public record AcceptedInvitationResponse(UUID memberId, UUID merchantId, String role, List<UUID> storeIds) {
}
