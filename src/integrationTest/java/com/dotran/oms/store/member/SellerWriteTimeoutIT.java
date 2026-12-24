package com.dotran.oms.store.member;

import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.support.Concurrency;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The deadline of a seller write (10 s; an import's own setting, 4 s here) bounds how long it holds the acting member's
 * row, and a registration's how long it waits for another one of the same account. All run at once: about 10 s in total.
 */
@DisplayName("Seller writes: the transaction deadline")
class SellerWriteTimeoutIT extends SellerApplicationIT {

    @Test
    @DisplayName("rows held past the deadline: writes → 500 (not 409, not MEMBER_BUSY), import → 200 FAILED; nothing written")
    void deadline() throws Exception {
        Map<String, String> before = content();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> tx().executeWithoutResult(status -> {
                jdbc.queryForList("SELECT 1 FROM store_products WHERE id = ? FOR UPDATE", product);
                jdbc.queryForList("SELECT 1 FROM product_collections WHERE collection_id = ? FOR UPDATE", collection);
                // an uncommitted SKU with the code the import inserts: its unique index makes the import wait
                jdbc.update("INSERT INTO product_skus (id, product_id, store_id, sku, name, price, currency, status, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 'IMP-1', 'x', 1, 'VND', 'ACTIVE', now(), now())",
                        UUID.randomUUID(), product, store);
                // an uncommitted registration of the same account: the next one waits for its counter row
                jdbc.update("INSERT INTO merchant_registration_counters (user_id, registered) VALUES ('kc-new', 1)");
                held.countDown();
                try {
                    assertThat(release.await(25, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                status.setRollbackOnly();
            }));
            Concurrency.await(held);
            Future<MockHttpServletResponse> update = pool.submit(() -> call(UPDATE_PRODUCT, MANAGER));
            Future<MockHttpServletResponse> removeProducts = pool.submit(() -> call(REMOVE_PRODUCTS, OWNER));
            Future<MockHttpServletResponse> register = pool.submit(() -> perform("kc-new", HttpMethod.POST,
                    "/v1/store/merchants", "{\"code\": \"COFFEE\", \"name\": \"Coffee\"}"));
            Future<MockHttpServletResponse> imported = pool.submit(() -> call(IMPORT, MANAGER));

            MockHttpServletResponse importAnswer = imported.get(10, TimeUnit.SECONDS);
            assertThat(importAnswer.getStatus()).as(importAnswer.getContentAsString()).isEqualTo(200);
            assertThat((String) JsonPath.read(importAnswer.getContentAsString(), "$.status")).isEqualTo("FAILED");
            assertThat((String) JsonPath.read(importAnswer.getContentAsString(), "$.errorMessage"))
                    .isEqualTo(Constants.ERROR_MSG_IMPORT_FAILED);
            for (Future<MockHttpServletResponse> write : java.util.List.of(update, removeProducts, register)) {
                MockHttpServletResponse answer = write.get(20, TimeUnit.SECONDS);
                assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(500);
            }
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
    }
}
