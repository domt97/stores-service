package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Invitations; {@code status} PENDING, ACCEPTED, REVOKED or EXPIRED; {@code nextAfter} null on the last page. */
public record InvitationPageResponse(List<Item> items, String nextAfter) {

    public record Item(UUID invitationId, String role, List<UUID> storeIds, String status, Instant expiresAt,
                       UUID createdByMemberId, Instant createdAt, String acceptedByUserId) {
    }
}
