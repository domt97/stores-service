package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.UUID;

/** The invitation's status after the call (REVOKED). */
public record RevokeInvitationResponse(UUID invitationId, String status) {
}
