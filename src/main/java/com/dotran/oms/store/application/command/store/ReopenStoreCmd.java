package com.dotran.oms.store.application.command.store;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ReopenStoreCmd {

    private MerchantId merchantId;

    private StoreId storeId;

    /** The signed-in user; set by the controller, checked by SellerAccessGuard. */
    private UserId actor;
}
