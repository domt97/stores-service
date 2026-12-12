package com.dotran.oms.store.infrastructure.rest.dto.request;

import java.util.UUID;

/** Optional merchant filter and the {@code nextCursor} of the previous call (null = from the start). */
public record RepublishMembersRequest(UUID merchantId, UUID after) {
}
