package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.time.Instant;
import java.util.UUID;

/**
 * The new invitation and its code, shown once: give the code to the person invited. {@code toString} never prints the
 * code (Spring MVC logs the response object at DEBUG).
 */
public record CreatedInvitationResponse(UUID invitationId, String code, Instant expiresAt) {

    @Override
    public String toString() {
        return "CreatedInvitationResponse[invitationId=" + invitationId + ", code=[redacted], expiresAt=" + expiresAt
                + "]";
    }
}
