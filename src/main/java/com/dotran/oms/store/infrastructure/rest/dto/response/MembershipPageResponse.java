package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.List;
import java.util.UUID;

/** The signed-in user's memberships; {@code nextAfter} is null on the last page. */
public record MembershipPageResponse(List<Item> items, String nextAfter) {

    public record Item(UUID memberId, UUID merchantId, String merchantName, String role) {
    }
}
