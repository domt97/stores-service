package com.dotran.oms.store.application.dto.member;

import java.util.List;
import java.util.UUID;

/** One keyset page; {@code nextAfter} is null on the last page. */
public record PageDto<T>(List<T> items, UUID nextAfter) {
}
