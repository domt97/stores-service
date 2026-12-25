package com.dotran.oms.store.application.dto.cartitems;

import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.enums.ProductSkuStatus;
import com.dotran.oms.store.domain.enums.ProductStatus;
import com.dotran.oms.store.domain.enums.StoreStatus;
import com.dotran.oms.store.domain.valueobject.OpenStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Current facts of a cart's items and stores (ADR 0011), one entry per requested store in request order. Raw, advisory. */
public record CartItemsDto(Instant now, List<StoreItems> stores) {

    /** {@code found = false} (every fact null): the store does not exist or is not this merchant's; nothing tells which. */
    public record StoreItems(UUID merchantId, UUID storeId, boolean found, String name, StoreStatus status,
                             MerchantStatus merchantStatus, String currency, OpenStatus openStatus, List<Item> skus) {

        public static StoreItems notFound(UUID merchantId, UUID storeId, List<Item> skus) {
            return new StoreItems(merchantId, storeId, false, null, null, null, null, null, skus);
        }
    }

    /** One distinct requested code, in request order; product fields null when {@code found = false}. */
    public record Item(String sku, boolean found, UUID productId, String productName, String skuName,
                       String thumbnailUrl, BigDecimal price, String currency, ProductSkuStatus status,
                       ProductStatus productStatus) {

        public static Item notFound(String sku) {
            return new Item(sku, false, null, null, null, null, null, null, null, null);
        }

        public static Item of(CartItemRow row) {
            return new Item(row.sku(), true, row.productId(), row.productName(), row.skuName(), row.thumbnailUrl(),
                    row.price(), row.currency(), row.status(), row.productStatus());
        }
    }
}
