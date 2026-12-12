package com.dotran.oms.store.infrastructure.rest.dto.response;

import java.util.List;
import java.util.UUID;

/** The stores a member holds; {@code nextAfter} is null on the last page. */
public record MemberStorePageResponse(List<Item> items, String nextAfter) {

    public record Item(UUID storeId, String code, String name, String status) {
    }
}
