package com.dotran.oms.store.infrastructure.rest.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * The items of a cart (BR-CRT-07): 1..10 stores, each once, each with at least one SKU code, 1..100 codes in all. The codes
 * themselves are not validated here: a null, blank or unknown one comes back {@code found = false}.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CartItemsRequest {

    public static final int MAX_STORES = 10;
    public static final int MAX_SKUS = 100;

    @NotEmpty
    @Size(max = MAX_STORES)
    @CartStores
    private List<@NotNull @Valid StoreItems> stores;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StoreItems {

        @NotNull
        private UUID merchantId;

        @NotNull
        private UUID storeId;

        @NotEmpty
        private List<String> skus;
    }
}
