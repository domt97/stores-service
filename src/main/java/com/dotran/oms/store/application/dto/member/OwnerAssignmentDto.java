package com.dotran.oms.store.application.dto.member;

import java.util.UUID;

/** The merchant's OWNER after an assignment; {@code changed} is false when the user already was the OWNER (D-A3). */
public record OwnerAssignmentDto(UUID memberId, UUID merchantId, String userId, String role, long version,
                                 boolean changed) {
}
