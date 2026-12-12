package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.UUID;

/**
 * Finished only when {@code busy} is false and {@code nextCursor} is null; otherwise call again with
 * {@code after = nextCursor}.
 */
public record RepublishResultResponse(int published, UUID nextCursor, boolean busy) {
}
