package com.dotran.oms.store.application.dto.invitation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An invitation as its readers see it: {@code status} is PENDING, ACCEPTED, REVOKED or EXPIRED (a PENDING one past its
 * expiry). Never the code.
 */
public record InvitationDto(UUID invitationId, String role, List<UUID> storeIds, String status, Instant expiresAt,
                            UUID createdByMemberId, Instant createdAt, String acceptedByUserId) {
}
