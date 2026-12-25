package com.dotran.oms.store.infrastructure.persistence;

import com.dotran.oms.store.domain.exception.StoreCodeTakenException;
import org.springframework.dao.DataIntegrityViolationException;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.store.application.dto.cartitems.StoreKey;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.domain.model.Store;
import com.dotran.oms.store.infrastructure.mapper.StorePersistenceMapper;
import com.dotran.oms.store.infrastructure.persistence.entity.StoreEntity;
import com.dotran.oms.store.infrastructure.persistence.jpa.SpringDataStoreRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@PersistenceAdapter
@RequiredArgsConstructor
@Slf4j
public class StorePersistenceAdapter implements StoreRepository {

    /** One code per merchant (V4); the other integrity errors stay what they are. */
    static final String CODE_CONSTRAINT = "uk_merchant_store_code";

    private final SpringDataStoreRepository springDataStoreRepository;
    private final StorePersistenceMapper storePersistenceMapper;

    @Override
    public Store create(Store store) {
        StoreEntity storeEntity = storePersistenceMapper.fromStoreToEntity(store);
        storeEntity.setAddress(storePersistenceMapper.fromAddressToStoreAddressEntity(store.getAddress(), storeEntity));
        storeEntity.setConfig(storePersistenceMapper.fromStoreConfigToStoreConfigEntity(store.getConfig(), storeEntity));
        storeEntity.setBusinessHours(storePersistenceMapper.fromBusinessHourListToEntities(store.getBusinessHours(), storeEntity));

        StoreEntity savedStore;
        try {
            savedStore = springDataStoreRepository.saveAndFlush(storeEntity);
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.violates(e, CODE_CONSTRAINT)) {
                throw new StoreCodeTakenException();
            }
            throw e;
        }

        return storePersistenceMapper.fromEntityToStore(savedStore);
    }

    @Override
    public Store update(Store store) {
        StoreEntity storeEntity = springDataStoreRepository
                .findByMerchantIdAndId(store.getMerchantId().getValue(), store.getId().getValue())
                .orElseThrow(NotFoundException::new);

        this.updateStore(storeEntity, store);

        StoreEntity closedStore = springDataStoreRepository.save(storeEntity);

        return storePersistenceMapper.fromEntityToStore(closedStore);
    }

    @Override
    public Optional<Store> findByMerchantIdAndStoreId(MerchantId merchantId, StoreId storeId) {
        return springDataStoreRepository.findByMerchantIdAndId(merchantId.getValue(), storeId.getValue())
                .map(storePersistenceMapper::fromEntityToStore);
    }

    @Override
    public List<Store> findAllByMerchantAndStore(Collection<StoreKey> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        Set<StoreKey> pairs = Set.copyOf(keys);
        return springDataStoreRepository.findByMerchantIdInAndIdIn(
                        pairs.stream().map(k -> k.merchantId().getValue()).collect(Collectors.toSet()),
                        pairs.stream().map(k -> k.storeId().getValue()).collect(Collectors.toSet())).stream()
                .filter(e -> pairs.contains(new StoreKey(MerchantId.of(e.getMerchantId()), StoreId.of(e.getId()))))
                .map(storePersistenceMapper::fromEntityToStore)
                .toList();
    }

    @Override
    public Store close(Store store) {
        StoreEntity storeEntity = springDataStoreRepository
                .findByMerchantIdAndId(store.getMerchantId().getValue(), store.getId().getValue())
                .orElseThrow(NotFoundException::new);

        this.updateStore(storeEntity, store);

        StoreEntity closedStore = springDataStoreRepository.save(storeEntity);

        return storePersistenceMapper.fromEntityToStore(closedStore);
    }

    @Override
    public Store reopen(Store store) {
        StoreEntity storeEntity = springDataStoreRepository
                .findByMerchantIdAndId(store.getMerchantId().getValue(), store.getId().getValue())
                .orElseThrow(NotFoundException::new);

        this.updateStore(storeEntity, store);

        StoreEntity closedStore = springDataStoreRepository.save(storeEntity);

        return storePersistenceMapper.fromEntityToStore(closedStore);
    }

    @Override
    public Optional<String> findCurrency(MerchantId merchantId, StoreId storeId) {
        return springDataStoreRepository.findCurrency(merchantId.getValue(), storeId.getValue());
    }

    @Override
    public boolean existsByMerchantIdAndStoreId(MerchantId merchantId, StoreId storeId) {
        return springDataStoreRepository.existsByMerchantIdAndId(merchantId.getValue(), storeId.getValue());
    }

    private void updateStore(StoreEntity storeEntity, Store store) {
        storePersistenceMapper.updateStoreEntity(storeEntity, store);
        storePersistenceMapper.updateStoreAddress(storeEntity.getAddress(), store.getAddress());
        storePersistenceMapper.updateStoreConfig(storeEntity.getConfig(), store.getConfig());
        storePersistenceMapper.updateBusinessHours(storeEntity.getBusinessHours(), store.getBusinessHours());
    }
}
