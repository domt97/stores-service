package com.dotran.oms.store.application.command.collection;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class GetListCollectionCmd {

    private MerchantId merchantId;
    private StoreId storeId;

    /** The signed-in user; set by the controller, checked by SellerAccessGuard. */
    private UserId actor;
}
