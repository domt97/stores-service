package com.dotran.oms.store.application.command.cartitems;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.List;

/** The items of a cart, per store; the codes as they were sent (a null or malformed one is answered as not found). */
public record GetCartItemsCmd(List<StoreItems> stores) {

    public record StoreItems(MerchantId merchantId, StoreId storeId, List<String> skus) {
    }
}
