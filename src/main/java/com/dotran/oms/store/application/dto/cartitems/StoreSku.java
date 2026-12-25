package com.dotran.oms.store.application.dto.cartitems;

import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;

/** One SKU code of one store. */
public record StoreSku(StoreId storeId, SKU sku) {
}
