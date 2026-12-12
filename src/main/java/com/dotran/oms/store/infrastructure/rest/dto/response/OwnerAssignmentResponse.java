package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.UUID;

/** The OWNER after the call; {@code changed} is false when the user already was the OWNER (nothing written). */
public record OwnerAssignmentResponse(UUID memberId, UUID merchantId, String userId, String role, long version,
                                      boolean changed) {
}
