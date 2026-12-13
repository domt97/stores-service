package com.dotran.oms.store.application.dto.invitation;

import java.time.Instant;
import java.util.UUID;

/** A new invitation and its code, shown once. {@code toString} never prints the code (it is a bearer secret). */
public record CreatedInvitationDto(UUID invitationId, String code, Instant expiresAt) {

    @Override
    public String toString() {
        return "CreatedInvitationDto[invitationId=" + invitationId + ", code=[redacted], expiresAt=" + expiresAt + "]";
    }
}
