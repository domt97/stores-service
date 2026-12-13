package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.List;

/** ACTIVE members; {@code nextAfter} null on the last page. */
public record MemberPageResponse(List<MemberResponse> items, String nextAfter) {
}
