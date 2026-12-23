package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.command.store.CloseStoreCmd;
import com.dotran.oms.store.application.service.member.SellerAccessGuard;
import com.dotran.oms.store.application.usecase.member.AssignMerchantOwnerUseCase;
import com.dotran.oms.store.application.usecase.member.EditMemberUseCase;
import com.dotran.oms.store.application.usecase.member.RemoveMemberUseCase;
import com.dotran.oms.store.application.usecase.store.CloseStoreUseCase;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.support.Concurrency;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A seller write against a change of the member who makes it (M5). One side is held in an open transaction, the other is
 * seen waiting on the member's row; then the first commits.
 */
@DisplayName("Seller writes vs changes of the acting member")
class SellerWriteRaceIT extends SellerApplicationIT {

    private static final String LOCK_ROW = "SELECT 1 FROM merchant_members WHERE id = ? FOR NO KEY UPDATE";

    @Autowired private CloseStoreUseCase close;
    @Autowired private RemoveMemberUseCase remove;
    @Autowired private EditMemberUseCase edit;
    @Autowired private AssignMerchantOwnerUseCase assign;
    @Autowired private SellerAccessGuard guard;
    @Autowired private MeterRegistry registry;
    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    @AfterEach
    void stop() throws Exception {
        pool.shutdownNow();
        assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
    }

    private MerchantId m() {
        return MerchantId.of(merchant);
    }

    private MerchantMemberId id(String user) {
        return MerchantMemberId.of(memberIds.get(user));
    }

    private void closeAs(String user) {
        close.close(CloseStoreCmd.builder().merchantId(m()).storeId(StoreId.of(store)).actor(UserId.of(user)).build());
    }

    private void removeManager() {
        remove.remove(m(), id(MANAGER), UserId.of(OWNER));
    }

    private String statusOf(UUID storeId) {
        return jdbc.queryForObject("SELECT status FROM stores WHERE id = ?", String.class, storeId);
    }

    /** Runs {@code work} in a transaction that stays open until {@code release}; returns once the work is done. */
    private Future<?> held(Runnable work, CountDownLatch release) {
        CountDownLatch done = new CountDownLatch(1);
        Future<?> future = pool.submit(() -> tx().executeWithoutResult(status -> {
            work.run();
            done.countDown();
            Concurrency.await(release);
        }));
        Concurrency.await(done);
        return future;
    }

    @Test
    @DisplayName("EVERY write takes the member's row: while it is being changed → 503 MEMBER_BUSY, nothing written")
    void everyWriteLocksTheActor() throws Exception {
        List<Endpoint> writes = lockingWrites();
        Map<String, String> before = content();
        double busy = registry.get("store.member.busy").counter().count();
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = held(() -> jdbc.queryForList(LOCK_ROW, memberIds.get(OWNER)), release);
        Map<Endpoint, Future<MockHttpServletResponse>> answers = new LinkedHashMap<>();
        try {
            // without prepare: the refusal comes before the state is looked at
            writes.forEach(e -> answers.put(e, pool.submit(() -> call(e.prepare(null), OWNER))));
            for (Map.Entry<Endpoint, Future<MockHttpServletResponse>> a : answers.entrySet()) {
                MockHttpServletResponse r = a.getValue().get(20, TimeUnit.SECONDS);
                assertThat(r.getStatus()).as(a.getKey() + " " + r.getContentAsString()).isEqualTo(503);
                assertThat((String) JsonPath.read(r.getContentAsString(), "$.code")).isEqualTo("MEMBER_BUSY");
                assertThat(r.getHeader("Retry-After")).isEqualTo("1");
            }
        } finally {
            release.countDown();
        }
        holder.get(5, TimeUnit.SECONDS);
        assertThat(registry.get("store.member.busy").counter().count() - busy).as("one per 503").isEqualTo(writes.size());
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
    }

    /** The write holds the row; {@code change} waits for it, then both are done. Returns the member as changed. */
    private Map<String, Object> writeThenChange(String user, Runnable change) throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Future<?> write = held(() -> closeAs(user), release);
        Future<?> changing = pool.submit(change);
        Concurrency.awaitLockWait(jdbc, 1500);
        assertThat(changing.isDone()).isFalse();
        release.countDown();
        write.get(5, TimeUnit.SECONDS);
        changing.get(5, TimeUnit.SECONDS);

        assertThat(statusOf(store)).isEqualTo("CLOSED");
        return jdbc.queryForMap("SELECT role, status FROM merchant_members WHERE id = ?", memberIds.get(user));
    }

    @Test
    @DisplayName("the write is first: the removal waits, both happen")
    void writeThenRemoval() throws Exception {
        assertThat(writeThenChange(MANAGER, this::removeManager)).containsEntry("status", "REMOVED");
    }

    @Test
    @DisplayName("the write is first: the edit (demotion) waits, both happen")
    void writeThenDemotion() throws Exception {
        assertThat(writeThenChange(MANAGER, () -> edit.edit(new EditMemberCmd(m(), id(MANAGER), "STAFF", List.of(store),
                0L, UserId.of(OWNER))))).containsEntry("role", "STAFF").containsEntry("status", "ACTIVE");
    }

    @Test
    @DisplayName("the write is first: the transfer waits, both happen")
    void writeThenTransfer() throws Exception {
        assertThat(writeThenChange(OWNER, () -> assign.assign(new AssignOwnerCmd(m(), "kc-next", UserId.of("kc-admin")))))
                .containsEntry("status", "REMOVED");
    }

    /** {@code change} commits while the write waits for the row; the write is then refused as {@code expected}. */
    private void changeThenWrite(Runnable change, Endpoint write, String user, String expected) throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Future<?> changing = held(change, release);
        Future<MockHttpServletResponse> answer = pool.submit(() -> call(write, user));
        Concurrency.awaitLockWait(jdbc, 1500);
        release.countDown();
        changing.get(5, TimeUnit.SECONDS);
        MockHttpServletResponse r = answer.get(5, TimeUnit.SECONDS);

        assertThat(r.getStatus() + " " + JsonPath.read(r.getContentAsString(), "$.error")).startsWith(expected);
        assertThat(statusOf(store)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stores WHERE code = 'NEW1'", Integer.class)).isZero();
    }

    @Test
    @DisplayName("the removal is first: the waiting write → 404 \"Merchant not found\"")
    void removalThenWrite() throws Exception {
        changeThenWrite(this::removeManager, CLOSE, MANAGER, "404 Merchant not found");
    }

    @Test
    @DisplayName("the store is taken away first: the waiting write → 404 \"Store not found\"")
    void storeTakenAwayThenWrite() throws Exception {
        changeThenWrite(() -> edit.edit(new EditMemberCmd(m(), id(MANAGER), "MANAGER", List.of(otherStore), 0L,
                UserId.of(OWNER))), CLOSE, MANAGER, "404 Store not found");
    }

    @Test
    @DisplayName("demoted to STAFF first: the waiting write → 403")
    void demotionThenWrite() throws Exception {
        changeThenWrite(() -> edit.edit(new EditMemberCmd(m(), id(MANAGER), "STAFF", List.of(store), 0L,
                UserId.of(OWNER))), CLOSE, MANAGER, "403");
    }

    @Test
    @DisplayName("the merchant is transferred first: the old OWNER's waiting create-store → 404")
    void transferThenCreateStore() throws Exception {
        changeThenWrite(() -> assign.assign(new AssignOwnerCmd(m(), "kc-next", UserId.of("kc-admin"))), CREATE_STORE,
                OWNER, "404 Merchant not found");
    }

    @Test
    @DisplayName("an import whose member is removed while the file is read → 404, not 200 FAILED; nothing imported")
    void removalDuringImport() throws Exception {
        org.mockito.Mockito.when(reader.read(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
                    removeManager();
                    return importFile("IMP-1");
                });

        assertThat(call(IMPORT, MANAGER).getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM product_skus WHERE sku = 'IMP-1'", Integer.class)).isZero();
    }

    @Test
    @DisplayName("two writes of one member do not wait for each other, also while a removal waits for the first")
    void sharedLocksPassAWaitingRemoval() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Future<?> first = held(() -> closeAs(MANAGER), release);
        Future<?> removal = pool.submit(this::removeManager);
        Concurrency.awaitLockWait(jdbc, 1500);
        // another table than the first write, so only the member's row could make it wait
        Endpoint create = EDITOR.stream().filter(e -> e.handler().endsWith("/collections")).findFirst().orElseThrow();
        assertThat(call(create, MANAGER).getStatus()).isEqualTo(201);
        release.countDown();
        first.get(5, TimeUnit.SECONDS);
        removal.get(5, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("the 2 s wait is for the member's row only: the transaction's own lock_timeout is as it was")
    void lockTimeoutRestored() {
        for (String own : List.of("0", "7s")) {
            String after = tx().execute(status -> {
                jdbc.queryForList("SELECT set_config('lock_timeout', ?, true)", own);
                guard.lockStoreEditor(m(), StoreId.of(store), UserId.of(MANAGER));
                return jdbc.queryForObject("SELECT current_setting('lock_timeout')", String.class);
            });
            assertThat(after).isEqualTo(own);
        }
    }

    @Test
    @DisplayName("a write that waits 3 s for a product row still succeeds, as before the access check")
    void waitsForItsOwnRows() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = held(() -> jdbc.queryForList("SELECT 1 FROM store_products WHERE id = ? FOR UPDATE", product),
                release);
        Future<MockHttpServletResponse> update = pool.submit(() -> call(UPDATE_PRODUCT, MANAGER));
        Concurrency.awaitLockWait(jdbc, 1500);
        Concurrency.sleep(3000);
        assertThat(update.isDone()).isFalse();
        release.countDown();
        holder.get(5, TimeUnit.SECONDS);
        assertThat(update.get(5, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
    }
}
