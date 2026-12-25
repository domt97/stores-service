package com.dotran.oms.store.infrastructure.rest.dto.response;

import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.enums.OpenReason;
import com.dotran.oms.store.domain.enums.ProductSkuStatus;
import com.dotran.oms.store.domain.enums.ProductStatus;
import com.dotran.oms.store.domain.enums.StoreStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Current facts of a cart's items and stores (ADR 0011). Advisory and raw: cart-service makes the flags. */
public record CartItemsResponse(Instant now, List<StoreItems> stores) {

    /**
     * One per requested store, in request order. {@code found = false}: the store does not exist or is not this merchant's;
     * every fact is null and {@code reasons} is empty.
     */
    public record StoreItems(UUID merchantId, UUID storeId, boolean found, String name, StoreStatus status,
                             MerchantStatus merchantStatus, String currency, Boolean open, List<OpenReason> reasons,
                             List<Item> skus) {
    }

    /** One per distinct requested code, in request order; product fields null when {@code found = false}. */
    public record Item(String sku, boolean found, UUID productId, String productName, String skuName,
                       String thumbnailUrl, BigDecimal price, String currency, ProductSkuStatus status,
                       ProductStatus productStatus) {
    }
}
