package com.dotran.oms.store.application.service.storeconfig;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.storeconfig.UpdateStoreConfigCmd;
import com.dotran.oms.store.application.dto.StoreDetailDto;
import com.dotran.oms.store.application.mapper.StoreDataMapper;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.application.service.member.SellerAccessGuard;
import com.dotran.oms.store.application.usecase.storeconfig.SettingStoreConfigUseCase;
import com.dotran.oms.store.domain.exception.StoreNotFoundException;
import com.dotran.oms.store.domain.model.Store;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@UseCase
@RequiredArgsConstructor
public class SettingStoreConfigService implements SettingStoreConfigUseCase {

    private final SellerAccessGuard accessGuard;
    private final StoreRepository storeRepository;
    private final StoreDataMapper storeDataMapper;

    @Override
    @Transactional(timeout = 10)
    public StoreDetailDto setupStoreConfig(UUID merchantIdString, UUID storeIdString, UpdateStoreConfigCmd cmd, UserId actor) {
        MerchantId merchantId = MerchantId.of(merchantIdString);
        StoreId storeId = StoreId.of(storeIdString);
        accessGuard.lockStoreEditor(merchantId, storeId, actor);

        Store store = storeRepository.findByMerchantIdAndStoreId(merchantId, storeId)
                .orElseThrow(StoreNotFoundException::new);

        store.updateConfig(
                cmd.isAutoAcceptOrder(),
                cmd.isAllowPreOrder(),
                cmd.getOpeningTime(),
                cmd.getClosingTime(),
                cmd.getTimeZone(),
                cmd.getCurrency(),
                cmd.getPreparationTimeMinutes(),
                cmd.getMaxOrdersPerDay());

        Store updatedStore = storeRepository.update(store);

        return storeDataMapper.toStoreDetailDto(updatedStore);
    }
}
