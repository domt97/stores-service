package com.dotran.oms.store.application.usecase.cartitems;

import com.dotran.oms.store.application.command.cartitems.GetCartItemsCmd;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;

public interface GetCartItemsUseCase {

    CartItemsDto get(GetCartItemsCmd cmd);
}
