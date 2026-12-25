package com.dotran.oms.store.application.service.store;

import com.dotran.oms.store.domain.valueobject.StoreConfig;
import com.dotran.oms.store.application.service.member.SellerAccessGuard;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.store.application.command.store.CreateStoreCmd;
import com.dotran.oms.store.application.dto.StoreDetailDto;
import com.dotran.oms.store.application.mapper.StoreDataMapper;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.application.repository.MerchantRepository;
import com.dotran.oms.store.domain.enums.StoreStatus;
import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.model.Merchant;
import com.dotran.oms.store.domain.model.Store;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@DisplayName("CreateStoreService")
class CreateStoreServiceTest {

    @Mock private SellerAccessGuard accessGuard;
    @Mock private StoreRepository storeRepository;
    @Mock private MerchantRepository merchantRepository;
    @Mock private StoreDataMapper storeDataMapper;

    @InjectMocks
    private CreateStoreService createStoreService;

    @Test
    @DisplayName("throws NotFoundException when the merchant does not exist")
    void throwsException_whenMerchantNotFound() {
        MerchantId merchantId = MerchantId.newMerchantId();
        CreateStoreCmd cmd = CreateStoreCmd.builder()
                .merchantId(merchantId)
                .name("My Store")
                .code("STR001")
                .build();

        when(merchantRepository.findById(merchantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> createStoreService.create(cmd))
                .isInstanceOf(NotFoundException.class);
        verify(storeRepository, never()).create(any(Store.class));
    }

    @Test
    @DisplayName("creates a store and returns its DTO when merchant exists")
    void createsStore_andReturnsDto_whenMerchantFound() {
        MerchantId merchantId = MerchantId.newMerchantId();

        Merchant merchant = Merchant.builder()
                .id(merchantId)
                .code("ACME")
                .name("ACME Corp")
                .status(MerchantStatus.ACTIVE)
                .build();

        CreateStoreCmd cmd = CreateStoreCmd.builder()
                .merchantId(merchantId)
                .name("My Store")
                .code("str001")
                .email("store@test.com")
                .phone("0123456789")
                .build();

        Store savedStore = Store.builder()
                .id(StoreId.newStoreId())
                .merchantId(merchantId)
                .name("My Store")
                .code("STR001")
                .status(StoreStatus.ACTIVE)
                .businessHours(new ArrayList<>())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        StoreDetailDto expectedDto = StoreDetailDto.builder()
                .id(UUID.randomUUID())
                .name("My Store")
                .status(StoreStatus.ACTIVE)
                .build();

        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(storeDataMapper.fromStoreConfigCmdToStoreConfig(any())).thenReturn(StoreConfig.builder().currency("vnd").build());
        when(storeRepository.create(any(Store.class))).thenReturn(savedStore);
        when(storeDataMapper.toStoreDetailDto(savedStore)).thenReturn(expectedDto);

        StoreDetailDto result = createStoreService.create(cmd);

        assertThat(result).isEqualTo(expectedDto);
        verify(storeRepository).create(argThat(store -> store.getMerchantId().equals(merchantId)
                && store.getCode().equals("STR001") && store.getConfig().getCurrency().equals("VND")));
    }
}
