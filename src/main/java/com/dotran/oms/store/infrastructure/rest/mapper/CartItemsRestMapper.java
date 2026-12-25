package com.dotran.oms.store.infrastructure.rest.mapper;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.command.cartitems.GetCartItemsCmd;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;
import com.dotran.oms.store.infrastructure.rest.dto.request.CartItemsRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.CartItemsResponse;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class CartItemsRestMapper {

    public GetCartItemsCmd toCmd(CartItemsRequest request) {
        return new GetCartItemsCmd(request.getStores().stream()
                .map(s -> new GetCartItemsCmd.StoreItems(MerchantId.of(s.getMerchantId()), StoreId.of(s.getStoreId()),
                        s.getSkus()))
                .toList());
    }

    public CartItemsResponse toResponse(CartItemsDto dto) {
        return new CartItemsResponse(dto.now(), dto.stores().stream().map(CartItemsRestMapper::toStore).toList());
    }

    private static CartItemsResponse.StoreItems toStore(CartItemsDto.StoreItems s) {
        var open = s.openStatus();
        return new CartItemsResponse.StoreItems(s.merchantId(), s.storeId(), s.found(), s.name(), s.status(),
                s.merchantStatus(), s.currency(), open == null ? null : open.open(),
                open == null ? List.of() : open.orderedReasons(),
                s.skus().stream().map(i -> new CartItemsResponse.Item(i.sku(), i.found(), i.productId(), i.productName(),
                        i.skuName(), i.thumbnailUrl(), i.price(), i.currency(), i.status(), i.productStatus())).toList());
    }
}
