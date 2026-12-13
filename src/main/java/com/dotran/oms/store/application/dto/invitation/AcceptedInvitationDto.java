package com.dotran.oms.store.application.dto.invitation;

import java.util.List;
import java.util.UUID;

/** The membership an accept created or brought back. */
public record AcceptedInvitationDto(UUID memberId, UUID merchantId, String role, List<UUID> storeIds) {
}
