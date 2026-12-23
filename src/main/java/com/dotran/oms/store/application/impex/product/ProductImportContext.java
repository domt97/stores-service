package com.dotran.oms.store.application.impex.product;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.domain.model.StoreProduct;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class ProductImportContext {

    private MerchantId merchantId;
    private StoreId storeId;
    /** Who imports: checked again, on the locked row, in the transaction that writes. */
    private UserId actor;
    private List<StoreProduct> products;
}
