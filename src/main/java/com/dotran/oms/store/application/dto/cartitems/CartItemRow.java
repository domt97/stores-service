package com.dotran.oms.store.application.dto.cartitems;

import com.dotran.oms.store.domain.enums.ProductSkuStatus;
import com.dotran.oms.store.domain.enums.ProductStatus;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One SKU of one store that is not removed, with its product. {@code thumbnailUrl} is the product's, else its first image
 * in the product page's order, else null.
 */
public record CartItemRow(UUID storeId, String sku, UUID productId, String productName, String skuName,
                          String thumbnailUrl, BigDecimal price, String currency, ProductSkuStatus status,
                          ProductStatus productStatus) {
}
