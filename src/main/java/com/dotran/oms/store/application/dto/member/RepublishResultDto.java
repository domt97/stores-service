package com.dotran.oms.store.application.dto.member;

import java.util.UUID;

/**
 * One republish call. Finished only when {@code busy} is false and {@code nextCursor} is null; otherwise call again with
 * {@code after = nextCursor} (null = from the start). {@code nextCursor} never passes a member that was not published.
 */
public record RepublishResultDto(int published, UUID nextCursor, boolean busy) {
}
