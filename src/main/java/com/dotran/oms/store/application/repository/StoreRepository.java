package com.dotran.oms.store.application.repository;

import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.store.application.dto.cartitems.StoreKey;
import com.dotran.oms.store.domain.model.Store;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StoreRepository {

    Store create(Store store);

    Store update(Store store);

    Optional<Store> findByMerchantIdAndStoreId(MerchantId merchantId, StoreId storeId);

    /** The stores among {@code keys} that belong to the merchant named with them (at most 10; one query). */
    List<Store> findAllByMerchantAndStore(Collection<StoreKey> keys);

    Store close(Store store);

    Store reopen(Store store);

    /** The currency in the settings of the merchant's store, as stored; empty when it has none (or there is no such store). */
    Optional<String> findCurrency(MerchantId merchantId, StoreId storeId);

    boolean existsByMerchantIdAndStoreId(MerchantId merchantId, StoreId storeId);
}
