package com.dotran.oms.store.domain.model;

import com.dotran.oms.store.domain.exception.StoreCurrencyFixedException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.store.domain.enums.StoreStatus;
import com.dotran.oms.store.domain.exception.StoreAlreadyClosedException;
import com.dotran.oms.store.domain.valueobject.StoreConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Store")
class StoreTest {

    private Store activeStore() {
        return Store.builder()
                .id(StoreId.newStoreId())
                .merchantId(MerchantId.newMerchantId())
                .name("Test Store")
                .code("TST001")
                .status(StoreStatus.ACTIVE)
                .businessHours(new ArrayList<>())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private Store closedStore() {
        return Store.builder()
                .id(StoreId.newStoreId())
                .merchantId(MerchantId.newMerchantId())
                .name("Test Store")
                .code("TST001")
                .status(StoreStatus.CLOSED)
                .businessHours(new ArrayList<>())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    @Nested
    @DisplayName("close")
    class Close {

        @Test
        @DisplayName("transitions status to CLOSED when store is ACTIVE")
        void closesActiveStore() {
            Store store = activeStore();
            store.close();
            assertThat(store.getStatus()).isEqualTo(StoreStatus.CLOSED);
        }

        @Test
        @DisplayName("throws StoreAlreadyClosedException when store is already CLOSED")
        void throwsException_whenAlreadyClosed() {
            Store store = closedStore();
            assertThatThrownBy(store::close)
                    .isInstanceOf(StoreAlreadyClosedException.class);
        }

        @Test
        @DisplayName("updates updatedAt when closing")
        void updatesTimestamp_whenClosing() {
            Store store = activeStore();
            Instant before = store.getUpdatedAt();
            store.close();
            assertThat(store.getUpdatedAt()).isAfterOrEqualTo(before);
        }
    }

    @Nested
    @DisplayName("reopen")
    class Reopen {

        @Test
        @DisplayName("transitions status to ACTIVE when store is CLOSED")
        void reopensClosedStore() {
            Store store = closedStore();
            store.reopen();
            assertThat(store.getStatus()).isEqualTo(StoreStatus.ACTIVE);
        }

        @Test
        @DisplayName("throws BusinessException when store is not CLOSED")
        void throwsException_whenNotClosed() {
            Store store = activeStore();
            assertThatThrownBy(store::reopen)
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("updates updatedAt when reopening")
        void updatesTimestamp_whenReopening() {
            Store store = closedStore();
            Instant before = store.getUpdatedAt();
            store.reopen();
            assertThat(store.getUpdatedAt()).isAfterOrEqualTo(before);
        }
    }

    @Nested
    @DisplayName("updateBusinessHour")
    class UpdateBusinessHour {

        @Test
        @DisplayName("updates only the matching day, leaving all other days unchanged")
        void updatesOnlyMatchingDay() {
            Store store = activeStore();
            store.addBusinessHour(BusinessHour.defaultConfig());

            LocalTime newOpen = LocalTime.of(10, 0);
            LocalTime newClose = LocalTime.of(22, 0);
            store.updateBusinessHour(DayOfWeek.MONDAY, newOpen, newClose, true);

            BusinessHour monday = store.getBusinessHours().stream()
                    .filter(bh -> bh.getDayOfWeek() == DayOfWeek.MONDAY)
                    .findFirst().orElseThrow();

            BusinessHour tuesday = store.getBusinessHours().stream()
                    .filter(bh -> bh.getDayOfWeek() == DayOfWeek.TUESDAY)
                    .findFirst().orElseThrow();

            assertThat(monday.getOpeningTime()).isEqualTo(newOpen);
            assertThat(monday.getClosingTime()).isEqualTo(newClose);
            assertThat(monday.isClosed()).isTrue();
            assertThat(tuesday.getOpeningTime()).isEqualTo(LocalTime.of(9, 0));
            assertThat(tuesday.getClosingTime()).isEqualTo(LocalTime.of(18, 0));
        }

        @Test
        @DisplayName("updates updatedAt after changing a business hour")
        void updatesTimestamp_afterChange() {
            Store store = activeStore();
            store.addBusinessHour(BusinessHour.defaultConfig());
            Instant before = store.getUpdatedAt();
            store.updateBusinessHour(DayOfWeek.MONDAY, LocalTime.of(10, 0), LocalTime.of(20, 0), false);
            assertThat(store.getUpdatedAt()).isAfterOrEqualTo(before);
        }
    }

    @Nested
    @DisplayName("updateConfig")
    class UpdateConfig {

        private Store storeWithConfig() {
            StoreConfig config = StoreConfig.builder()
                    .autoAcceptOrder(true)
                    .allowPreOrder(false)
                    .openingTime(LocalTime.of(9, 0))
                    .closingTime(LocalTime.of(18, 0))
                    .timeZone("UTC")
                    .currency("USD")
                    .preparationTimeMinutes(30)
                    .maxOrdersPerDay(100)
                    .build();
            return Store.builder()
                    .id(StoreId.newStoreId())
                    .merchantId(MerchantId.newMerchantId())
                    .name("Test Store")
                    .status(StoreStatus.ACTIVE)
                    .config(config)
                    .businessHours(new ArrayList<>())
                    .createdAt(Instant.now())
                    .updatedAt(Instant.now())
                    .build();
        }

        @Test
        @DisplayName("replaces config with updated values")
        void replacesConfig_withNewValues() {
            Store store = storeWithConfig();
            store.updateConfig(false, true, LocalTime.of(8, 0), LocalTime.of(22, 0), "UTC", " usd ", 15, 50);

            assertThat(store.getConfig().isAutoAcceptOrder()).isFalse();
            assertThat(store.getConfig().getCurrency()).as("the same currency, in capitals").isEqualTo("USD");
        }

        @Test
        @DisplayName("another currency, or none, is refused and nothing changes")
        void currencyIsFixed() {
            Store store = storeWithConfig();
            for (String currency : new String[]{"EUR", "", null, "U$D"}) {
                assertThatThrownBy(() -> store.updateConfig(false, true, null, null, "UTC", currency, 15, 50))
                        .isInstanceOfSatisfying(StoreCurrencyFixedException.class, e -> {
                            assertThat(e.getCode()).isEqualTo("STORE_CURRENCY_FIXED");
                            assertThat(e).hasMessageContaining("USD");
                        });
            }
            assertThat(store.getConfig().isAutoAcceptOrder()).isTrue();
        }

        @Test
        @DisplayName("a store without settings, or with an unusable currency, has no price currency: 400, no null pointer")
        void noPriceCurrency() {
            assertThatThrownBy(() -> activeStore().priceCurrency()).isInstanceOf(ValidationException.class)
                    .hasMessageContaining("no currency in its settings");
            Store broken = Store.builder().config(StoreConfig.builder().currency("1$2").build()).build();
            assertThatThrownBy(broken::priceCurrency).isInstanceOf(ValidationException.class);
            assertThat(Store.builder().config(StoreConfig.builder().currency("vnd").build()).build().priceCurrency()).isEqualTo("VND");
        }

        @Test
        @DisplayName("propagates BusinessException when opening time is not before closing time")
        void propagatesException_whenInvalidTimes() {
            Store store = storeWithConfig();
            assertThatThrownBy(() ->
                    store.updateConfig(true, false, LocalTime.of(18, 0), LocalTime.of(9, 0), "UTC", "USD", 30, 100))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("updates updatedAt after config change")
        void updatesTimestamp_afterConfigChange() {
            Store store = storeWithConfig();
            Instant before = store.getUpdatedAt();
            store.updateConfig(false, true, LocalTime.of(8, 0), LocalTime.of(20, 0), "UTC", "USD", 30, 100);
            assertThat(store.getUpdatedAt()).isAfterOrEqualTo(before);
        }
    }

    @Nested
    @DisplayName("activate / deactivate / changeName")
    class StateAndNameChanges {

        @Test
        @DisplayName("activate sets status to ACTIVE")
        void activate_setsStatusActive() {
            Store store = closedStore();
            store.activate();
            assertThat(store.getStatus()).isEqualTo(StoreStatus.ACTIVE);
        }

        @Test
        @DisplayName("deactivate sets status to INACTIVE")
        void deactivate_setsStatusInactive() {
            Store store = activeStore();
            store.deactivate();
            assertThat(store.getStatus()).isEqualTo(StoreStatus.INACTIVE);
        }

        @Test
        @DisplayName("changeName updates the store name")
        void changeName_updatesName() {
            Store store = activeStore();
            store.changeName("New Name");
            assertThat(store.getName()).isEqualTo("New Name");
        }
    }

    @Nested
    @DisplayName("initStore")
    class InitStore {

        @Test
        @DisplayName("creates a store with ACTIVE status")
        void createsActiveStore() {
            MerchantId merchantId = MerchantId.newMerchantId();
            Store store = Store.initStore(merchantId, "My Store", "STR001",
                    "a@b.com", "0123456789");

            assertThat(store.getStatus()).isEqualTo(StoreStatus.ACTIVE);
            assertThat(store.getMerchantId()).isEqualTo(merchantId);
            assertThat(store.getId()).isNotNull();
        }

        @Test
        @DisplayName("BR-STO-01: 1-20 of A-Z, 0-9 and _; small letters become capitals, spaces around are cut")
        void codeRule() {
            assertThat(code(" q1_nguyenHue ")).isEqualTo("Q1_NGUYENHUE");
            for (String good : new String[]{"Q", "9", "_", "A".repeat(20)}) {
                assertThat(code(good)).isEqualTo(good);
            }
            for (String bad : new String[]{null, "", "  ", "A".repeat(21), "Q1-HUE", "Q1 HUE", "Q1.HUE", "HU\u1EBE", "\u0131", "\u00DF",
                    "\uFF11", "Q1\n2"}) {
                assertThatThrownBy(() -> code(bad)).as("code %s", bad).isInstanceOf(ValidationException.class)
                        .hasMessageContaining("1 to 20");
            }
        }

        private String code(String code) {
            return Store.initStore(MerchantId.newMerchantId(), "My Store", code, null, null).getCode();
        }

        @Test
        @DisplayName("a new store needs settings with real money, kept in capitals")
        void currencyRule() {
            Store store = Store.initStore(MerchantId.newMerchantId(), "My Store", "STR001", null, null);
            store.addConfig(StoreConfig.builder().currency(" vnd ").preparationTimeMinutes(20).build());
            assertThat(store.getConfig().getCurrency()).isEqualTo("VND");
            assertThat(store.getConfig().getPreparationTimeMinutes()).as("the rest is kept").isEqualTo(20);

            for (String bad : new String[]{null, "", "ABC", "XXX", "XAU", "V1D", "\u0131NR"}) {
                assertThatThrownBy(() -> store.addConfig(StoreConfig.builder().currency(bad).build())).as("currency %s", bad)
                        .isInstanceOf(ValidationException.class).hasMessageContaining("ISO 4217");
            }
            assertThatThrownBy(() -> store.addConfig(null)).isInstanceOf(ValidationException.class);
        }

        @Test
        @DisplayName("initializes with an empty business hours list")
        void initializesWithEmptyBusinessHours() {
            Store store = Store.initStore(MerchantId.newMerchantId(), "My Store", "STR001",
                    "a@b.com", "0123456789");

            assertThat(store.getBusinessHours()).isNotNull().isEmpty();
        }
    }
}
