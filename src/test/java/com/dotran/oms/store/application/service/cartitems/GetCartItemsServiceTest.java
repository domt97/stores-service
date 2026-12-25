package com.dotran.oms.store.application.service.cartitems;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.command.cartitems.GetCartItemsCmd;
import com.dotran.oms.store.application.config.CartItemsLimits;
import com.dotran.oms.store.application.dto.cartitems.CartItemRow;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;
import com.dotran.oms.store.application.dto.cartitems.StoreKey;
import com.dotran.oms.store.application.dto.cartitems.StoreSku;
import com.dotran.oms.store.application.repository.MerchantRepository;
import com.dotran.oms.store.application.repository.StoreAvailabilityRepository;
import com.dotran.oms.store.application.repository.StoreProductRepository;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.common.id.StoreAvailabilityId;
import com.dotran.oms.store.domain.enums.AvailabilityType;
import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.enums.OpenReason;
import com.dotran.oms.store.domain.enums.ProductSkuStatus;
import com.dotran.oms.store.domain.enums.ProductStatus;
import com.dotran.oms.store.domain.enums.StoreStatus;
import com.dotran.oms.store.domain.model.BusinessHour;
import com.dotran.oms.store.domain.model.Store;
import com.dotran.oms.store.domain.model.StoreAvailability;
import com.dotran.oms.store.domain.valueobject.StoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("GetCartItemsService")
class GetCartItemsServiceTest {

    /** Monday 2026-11-16 10:00 in Ho Chi Minh City. */
    private static final Instant NOW = Instant.parse("2026-11-16T03:00:00Z");

    @Mock private StoreRepository stores;
    @Mock private MerchantRepository merchants;
    @Mock private StoreAvailabilityRepository windows;
    @Mock private StoreProductRepository products;
    @Mock private PlatformTransactionManager transactions;

    private final MerchantId merchantA = MerchantId.newMerchantId();
    private final MerchantId merchantB = MerchantId.newMerchantId();
    private final StoreId storeA = StoreId.newStoreId();
    private final StoreId storeB = StoreId.newStoreId();

    private GetCartItemsService service;

    @BeforeEach
    void setUp() {
        service = service(4, Duration.ofMillis(200));
    }

    private GetCartItemsService service(int permits, Duration wait) {
        CartItemsLimits limits = new CartItemsLimits();
        limits.setPermits(permits);
        limits.setPermitWait(wait);
        return new GetCartItemsService(stores, merchants, windows, products, Clock.fixed(NOW, ZoneOffset.UTC),
                transactions, limits);
    }

    private static Store store(MerchantId merchant, StoreId id, String name, String timeZone) {
        return Store.builder().id(id).merchantId(merchant).name(name).code(name).status(StoreStatus.ACTIVE)
                .config(StoreConfig.builder().timeZone(timeZone).currency("VND").build())
                .businessHours(List.of(BusinessHour.builder().dayOfWeek(DayOfWeek.MONDAY)
                        .openingTime(LocalTime.of(8, 0)).closingTime(LocalTime.of(18, 0)).build()))
                .build();
    }

    private void given(Store... found) {
        when(stores.findAllByMerchantAndStore(any())).thenReturn(List.of(found));
        lenient().when(merchants.findStatuses(any())).thenReturn(Map.of(merchantA, MerchantStatus.ACTIVE,
                merchantB, MerchantStatus.SUSPENDED));
        lenient().when(windows.findAllActiveCovering(any(), any())).thenReturn(List.of());
        lenient().when(products.findCartItemRows(any())).thenReturn(List.of());
    }

    private static GetCartItemsCmd.StoreItems items(MerchantId merchant, StoreId store, String... codes) {
        return new GetCartItemsCmd.StoreItems(merchant, store, Arrays.asList(codes));
    }

    private static GetCartItemsCmd cmd(GetCartItemsCmd.StoreItems... items) {
        return new GetCartItemsCmd(List.of(items));
    }

    private static CartItemRow row(StoreId store, String sku, String product) {
        return new CartItemRow(store.getValue(), sku, UUID.randomUUID(), product, "Size M", "https://img.test/" + product,
                new BigDecimal("25000.00"), "VND", ProductSkuStatus.INACTIVE, ProductStatus.ACTIVE);
    }

    @Test
    @DisplayName("stores and distinct codes in request order; the same code in two stores gets each store's own product")
    void facts() {
        given(store(merchantB, storeB, "B", "Asia/Ho_Chi_Minh"), store(merchantA, storeA, "A", "Asia/Ho_Chi_Minh"));
        when(products.findCartItemRows(any())).thenReturn(List.of(row(storeB, "TEA", "tea of B"), row(storeA, "TEA", "tea of A")));

        CartItemsDto dto = service.get(cmd(items(merchantA, storeA, "TEA", "GONE", "TEA", "tea"), items(merchantB, storeB, "TEA")));

        assertThat(dto.now()).isEqualTo(NOW);
        assertThat(dto.stores()).extracting(CartItemsDto.StoreItems::name).containsExactly("A", "B");
        assertThat(dto.stores()).extracting(CartItemsDto.StoreItems::merchantStatus)
                .containsExactly(MerchantStatus.ACTIVE, MerchantStatus.SUSPENDED);
        CartItemsDto.StoreItems a = dto.stores().get(0);
        assertThat(a.found()).isTrue();
        assertThat(a.currency()).isEqualTo("VND");
        assertThat(a.openStatus().open()).isTrue();
        assertThat(a.skus()).extracting(CartItemsDto.Item::sku).containsExactly("TEA", "GONE", "tea");
        assertThat(a.skus()).extracting(CartItemsDto.Item::found).containsExactly(true, false, false);
        assertThat(a.skus().get(0).productName()).isEqualTo("tea of A");
        assertThat(a.skus().get(0).status()).as("raw").isEqualTo(ProductSkuStatus.INACTIVE);
        assertThat(a.skus().get(1).productId()).isNull();
        assertThat(dto.stores().get(1).skus().get(0).productName()).isEqualTo("tea of B");
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("a store that is not found: only its entry, without facts; nothing is read for it")
    void storeNotFound() {
        given(store(merchantA, storeA, "A", "Asia/Ho_Chi_Minh"));

        CartItemsDto dto = service.get(cmd(items(merchantA, storeB, "X", "X"), items(merchantA, storeA, "TEA")));

        CartItemsDto.StoreItems missing = dto.stores().get(0);
        assertThat(missing).isEqualTo(CartItemsDto.StoreItems.notFound(merchantA.getValue(), storeB.getValue(),
                List.of(CartItemsDto.Item.notFound("X"))));
        assertThat(dto.stores().get(1).found()).isTrue();
        verify(stores).findAllByMerchantAndStore(List.of(new StoreKey(merchantA, storeB), new StoreKey(merchantA, storeA)));
        verify(merchants).findStatuses(Set.of(merchantA));
        verify(windows).findAllActiveCovering(List.of(storeA), NOW);
        verify(products).findCartItemRows(List.of(new StoreSku(storeA, SKU.of("TEA"))));
    }

    @Test
    @DisplayName("no store found: nothing else is read")
    void noStoreFound() {
        when(stores.findAllByMerchantAndStore(any())).thenReturn(List.of());
        assertThat(service.get(cmd(items(merchantA, storeA, "TEA"))).stores()).extracting(CartItemsDto.StoreItems::found)
                .containsExactly(false);
        verifyNoInteractions(merchants, windows, products);
    }

    @Test
    @DisplayName("null, blank, 101-character and NUL codes: not found, never queried; also when a store has nothing else")
    void impossibleCodes() {
        given(store(merchantA, storeA, "A", "Asia/Ho_Chi_Minh"));
        CartItemsDto dto = service.get(cmd(items(merchantA, storeA, null, " ", "X".repeat(101), "A\u0000B")));
        assertThat(dto.stores().get(0).skus()).hasSize(4).noneMatch(CartItemsDto.Item::found);
        verify(products).findCartItemRows(List.of());
    }

    @Test
    @DisplayName("a window closes only its own store; an unreadable time zone closes, never fails")
    void openStatus() {
        given(store(merchantA, storeA, "A", "Asia/Ho_Chi_Minh"), store(merchantB, storeB, "B", "Mars/Base"));
        when(windows.findAllActiveCovering(any(), eq(NOW))).thenReturn(List.of(StoreAvailability.builder()
                .id(StoreAvailabilityId.generateId()).storeId(storeA).type(AvailabilityType.HOLIDAY)
                .startTime(NOW.minusSeconds(60)).build()));
        CartItemsDto dto = service.get(cmd(items(merchantA, storeA, "X"), items(merchantB, storeB, "X")));
        assertThat(dto.stores().get(0).openStatus().reasons()).containsExactly(OpenReason.CLOSED_WINDOW);
        assertThat(dto.stores().get(1).openStatus().reasons()).containsExactly(OpenReason.INVALID_SCHEDULE);
    }

    @Test
    @DisplayName("the transaction is read-only and ends after 2 s")
    void transaction() {
        given(store(merchantA, storeA, "A", "Asia/Ho_Chi_Minh"));
        service.get(cmd(items(merchantA, storeA, "X")));
        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        assertThat(definition.getValue().isReadOnly()).isTrue();
        assertThat(definition.getValue().getTimeout()).isEqualTo(2);
    }

    @Test
    @DisplayName("the permit is free again after a read, also after one that failed")
    void permitReleased() {
        service = service(1, Duration.ZERO);
        when(stores.findAllByMerchantAndStore(any())).thenThrow(new IllegalStateException("db"));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.get(cmd(items(merchantA, storeA, "X")))).hasMessage("db");
        }
        verify(transactions, times(3)).getTransaction(any());
    }

    @Test
    @DisplayName("no free permit: busy, and no transaction (so no connection) was asked for; one that comes free in time is used")
    void busy() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        when(stores.findAllByMerchantAndStore(any())).thenAnswer(i -> {
            reading.countDown();
            assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        service = service(1, Duration.ofMillis(50));
        CompletableFuture<CartItemsDto> first = CompletableFuture.supplyAsync(() -> service.get(cmd(items(merchantA, storeA, "X"))));
        assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> service.get(cmd(items(merchantA, storeA, "X")))).isInstanceOf(CartItemsBusyException.class);
        verify(transactions, times(1)).getTransaction(any());

        go.countDown();
        assertThat(first.get(10, TimeUnit.SECONDS).stores()).hasSize(1);
        assertThat(service.get(cmd(items(merchantA, storeA, "X"))).stores()).hasSize(1);
    }

    @Test
    @DisplayName("interrupted while it waits: busy, the thread stays interrupted, nothing read")
    void interrupted() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> service.get(cmd(items(merchantA, storeA, "X")))).isInstanceOf(CartItemsBusyException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(transactions, never()).getTransaction(any());
    }
}
