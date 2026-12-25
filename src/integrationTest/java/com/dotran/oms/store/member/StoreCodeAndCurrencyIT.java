package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** BR-STO-01 and BR-STO-09 through the whole application: the answer, and for each refusal no table changed, nothing published. */
@DisplayName("Store codes and one currency per store")
class StoreCodeAndCurrencyIT extends SellerApplicationIT {

    @Autowired private StoreRepository storeRepository;

    private String stores() {
        return "/v1/store/merchants/" + merchant + "/stores";
    }

    private String path() {
        return stores() + "/" + store;
    }

    private void refused(int status, String code, String text, HttpMethod method, String path, String body) throws Exception {
        Map<String, String> before = content();
        published();

        MockHttpServletResponse response = perform(OWNER, method, path, body);

        String answer = response.getContentAsString();
        assertThat(response.getStatus()).as(answer).isEqualTo(status);
        assertThat((String) JsonPath.read(answer, "$.error")).contains(text);
        if (code != null) {
            assertThat((String) JsonPath.read(answer, "$.code")).isEqualTo(code);
        }
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
    }

    private static String product(String sku, String currency) {
        return """
                {"name": "Tea", "images": [], "skus": [{"sku": "%s", "name": "L", "price": 20, "currency": "%s"}]}"""
                .formatted(sku, currency);
    }

    private static String update(long version, String... skuAndCurrency) {
        StringBuilder skus = new StringBuilder();
        for (int i = 0; i < skuAndCurrency.length; i += 2) {
            skus.append(i == 0 ? "" : ",").append("""
                    {"sku": "%s", "name": "L", "price": 36000, "currency": "%s", "status": "ACTIVE"}"""
                    .formatted(skuAndCurrency[i], skuAndCurrency[i + 1]));
        }
        return "{\"version\": " + version + ", \"name\": \"Tea\", \"status\": \"ACTIVE\", \"images\": [], \"skus\": [" + skus + "]}";
    }

    private static String config(String currency) {
        return """
                {"autoAcceptOrder": true, "allowPreOrder": false, "timeZone": "Asia/Ho_Chi_Minh", "currency": "%s",
                 "preparationTimeMinutes": 25}""".formatted(currency);
    }

    @Test
    @DisplayName("the store's currency is read for the merchant's own store only")
    void currencyOfTheMerchantsStore() {
        assertThat(storeRepository.findCurrency(MerchantId.of(merchant), StoreId.of(store))).contains("VND");
        assertThat(storeRepository.findCurrency(MerchantId.newMerchantId(), StoreId.of(store))).isEmpty();
        assertThat(storeRepository.findCurrency(MerchantId.of(merchant), StoreId.newStoreId())).isEmpty();
    }

    private String storedCurrency() {
        return jdbc.queryForObject("SELECT currency FROM store_configs WHERE store_id = ?", String.class, store);
    }

    @Test
    @DisplayName("create store: capitals, the rule, and a code the merchant has already, in any letter case")
    void storeCode() throws Exception {
        String created = ok(OWNER, HttpMethod.POST, stores(), store(" q3_hue "));
        assertThat((String) JsonPath.read(created, "$.code")).isEqualTo("Q3_HUE");

        refused(409, "STORE_CODE_TAKEN", "already has this code", HttpMethod.POST, stores(), store("q3_Hue"));
        for (String bad : new String[]{"Q3-HUE", "Q3 HUE", "A".repeat(21), "\u0131"}) {
            refused(400, null, "1 to 20", HttpMethod.POST, stores(), store(bad));
        }
        for (String currency : new String[]{"ABC", "XXX"}) {
            refused(400, null, "ISO 4217", HttpMethod.POST, stores(), store("Q4").replace("\"VND\"", "\"" + currency + "\""));
        }
    }

    @Test
    @DisplayName("two stores created at once with one code: one 201, one 409")
    void sameCodeAtOnce() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        List<CompletableFuture<Integer>> calls = Stream.of("NEW_1", "new_1").map(code -> CompletableFuture.supplyAsync(() -> {
            try {
                start.await();
                return perform(OWNER, HttpMethod.POST, stores(), store(code)).getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        })).toList();

        assertThat(calls.stream().map(CompletableFuture::join).toList()).containsExactlyInAnyOrder(201, 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stores WHERE code = 'NEW_1'", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("settings: another currency is 409; the same one in small letters is saved in capitals")
    void settings() throws Exception {
        refused(409, "STORE_CURRENCY_FIXED", "VND", HttpMethod.PUT, path() + "/configs", config("USD"));

        jdbc.update("UPDATE store_configs SET currency = 'vnd' WHERE store_id = ?", store);
        ok(OWNER, HttpMethod.PUT, path() + "/configs", config("vnd"));
        assertThat(storedCurrency()).isEqualTo("VND");
    }

    @Test
    @DisplayName("create product: another currency is 400; a store that holds the currency in small letters works")
    void createProduct() throws Exception {
        refused(400, null, "Prices must be in VND, the currency of the store (SKU GREEN)", HttpMethod.POST, path() + "/products",
                product("GREEN", "usd"));

        jdbc.update("UPDATE store_configs SET currency = 'vnd' WHERE store_id = ?", store);
        String created = ok(OWNER, HttpMethod.POST, path() + "/products", product("GREEN", "VND"));
        assertThat((String) JsonPath.read(created, "$.skus[0].currency")).isEqualTo("VND");
    }

    @Test
    @DisplayName("update product: 400, or 409 with an old version; reviving a removed SKU in another currency is 400; "
            + "a retry of a committed update writes nothing")
    void updateProduct() throws Exception {
        String url = path() + "/products/" + product;
        refused(400, null, "SKU TEA-L", HttpMethod.PUT, url, update(0, "TEA-L", "USD"));

        String body = update(0, "TEA-M", "VND");
        ok(OWNER, HttpMethod.PUT, url, body);
        assertThat(published()).as("one event: its row inserted and deleted").isEqualTo(2);
        refused(409, null, "current version 1", HttpMethod.PUT, url, update(0, "TEA-M", "USD"));
        refused(400, null, "SKU TEA-L", HttpMethod.PUT, url, update(1, "TEA-M", "VND", "TEA-L", "USD"));

        Map<String, String> before = content();
        ok(OWNER, HttpMethod.PUT, url, body);
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
    }

    @Test
    @DisplayName("a stored USD SKU: the product cannot be saved as it is, only with a price in the store's currency or without the SKU")
    void storedInAnotherCurrency() throws Exception {
        jdbc.update("UPDATE product_skus SET currency = 'USD' WHERE product_id = ?", product);
        String url = path() + "/products/" + product;

        refused(400, null, "SKU TEA-L", HttpMethod.PUT, url, update(0, "TEA-L", "USD"));
        String updated = ok(OWNER, HttpMethod.PUT, url, update(0, "TEA-L", "VND"));

        assertThat((String) JsonPath.read(updated, "$.skus[0].currency")).isEqualTo("VND");
        assertThat(published()).as("one event: its row inserted and deleted").isEqualTo(2);
    }

    @Test
    @DisplayName("import: another currency ends the file with 200 FAILED, nothing written")
    void importFile() throws Exception {
        when(reader.read(any(), any(), any())).thenReturn(importFile("IMP-9", " usd "));
        Map<String, String> before = content();
        published();

        String answer = ok(OWNER, HttpMethod.POST, path() + "/products/import", "{\"fileName\": \"tea.xlsx\"}");

        assertThat((String) JsonPath.read(answer, "$.status")).isEqualTo("FAILED");
        assertThat(answer).contains("Prices must be in VND, the currency of the store (SKU IMP-9)");
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
    }

    @Test
    @DisplayName("a store with an unusable stored currency, or without settings: it still opens; its products cannot be priced (400)")
    void unusableCurrency() throws Exception {
        for (String sql : List.of("UPDATE store_configs SET currency = '1$2' WHERE store_id = ?",
                "DELETE FROM store_configs WHERE store_id = ?")) {
            jdbc.update(sql, store);
            assertThat(perform(null, HttpMethod.GET, path(), null).getStatus()).isEqualTo(200);
            String text = "no currency in its settings";
            refused(400, null, text, HttpMethod.POST, path() + "/products", product("GREEN", "VND"));
            refused(400, null, text, HttpMethod.PUT, path() + "/products/" + product, update(0, "TEA-L", "VND"));
            refused(400, null, text, HttpMethod.POST, path() + "/products/import", "{\"fileName\": \"tea.xlsx\"}");
            refused(400, null, text, HttpMethod.PUT, path() + "/configs", config("VND"));
        }
    }
}
