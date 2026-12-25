package com.dotran.oms.store.application.dto.cartitems;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;

/** A store as another service names it: only right when the store belongs to that merchant. */
public record StoreKey(MerchantId merchantId, StoreId storeId) {
}
