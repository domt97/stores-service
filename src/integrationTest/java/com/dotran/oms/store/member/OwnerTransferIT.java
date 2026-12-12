package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.dto.member.OwnerAssignmentDto;
import com.dotran.oms.store.application.service.member.AssignMerchantOwnerService;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.OwnerConflictException;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** OWNER assignment and transfer against Postgres: order, atomicity, the lock modes (C-L1) and the races. */
@DisplayName("OWNER assignment and transfer")
class OwnerTransferIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UserId ADMIN = UserId.of("kc-admin");

    @Autowired private AssignMerchantOwnerService service;
    private WalSlot wal;
    private ExecutorService pool;
    private UUID merchant;

    @BeforeEach
    void setUp() {
        wal = WalSlot.create(jdbc, "owner_transfer_it");
        pool = Executors.newFixedThreadPool(2);
        merchant = insertMerchant("PHO");
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        wal.drop();
    }

    private OwnerAssignmentDto assign(String user) {
        return service.assign(new AssignOwnerCmd(MerchantId.of(merchant), user, ADMIN));
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.queryForMap("SELECT role, status, version, updated_by_user_id FROM merchant_members WHERE id = ?", id);
    }

    private List<JsonNode> published() {
        return wal.changes().stream().filter(c -> c.isOutbox() && c.op().equals("INSERT")).map(c -> {
            try {
                return JSON.readTree(c.payload());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    @Test
    @DisplayName("transfer where the new OWNER's id sorts below the old: old REMOVED v+1 first, new OWNER v+1, two events")
    void transferOrder() {
        UUID lan = UUID.fromString("ffffffff-0000-0000-0000-000000000001");
        UUID tuan = UUID.fromString("00000000-0000-0000-0000-000000000001");
        insertMember(lan, merchant, "kc-lan", "OWNER", "ACTIVE", 2);
        insertMember(tuan, merchant, "kc-tuan", "STAFF", "REMOVED", 5);
        wal.changes();

        OwnerAssignmentDto dto = assign("kc-tuan");

        assertThat(dto.memberId()).isEqualTo(tuan);
        assertThat(row(lan)).containsEntry("status", "REMOVED").containsEntry("role", "OWNER")
                .containsEntry("version", 3L).containsEntry("updated_by_user_id", "kc-admin");
        assertThat(row(tuan)).containsEntry("status", "ACTIVE").containsEntry("role", "OWNER")
                .containsEntry("version", 6L);
        List<JsonNode> events = published();
        assertThat(events).hasSize(2);
        assertThat(events.get(0).get("memberId").asText()).isEqualTo(lan.toString());
        assertThat(events.get(0).get("status").asText()).isEqualTo("REMOVED");
        assertThat(events.get(0).get("allStores").asBoolean()).isFalse();
        assertThat(events.get(1).get("memberId").asText()).isEqualTo(tuan.toString());
        assertThat(events.get(1).get("allStores").asBoolean()).isTrue();
        assertThat(events.get(1).get("version").asLong()).isEqualTo(6);
    }

    @Test
    @DisplayName("to the current OWNER: nothing written, no event")
    void toCurrentOwner() {
        UUID lan = insertMember(merchant, "kc-lan", "OWNER", "ACTIVE", 4);
        wal.changes();

        assertThat(assign("kc-lan").changed()).isFalse();

        assertThat(row(lan)).containsEntry("version", 4L);
        assertThat(published()).isEmpty();
    }

    @Test
    @DisplayName("promote a STAFF member: its store rows are deleted")
    void promoteDeletesStores() {
        UUID store = UUID.randomUUID();
        jdbc.update("INSERT INTO stores (id, merchant_id, name, code, status) VALUES (?, ?, 'Q1', 'Q1', 'ACTIVE')",
                store, merchant);
        UUID hoa = insertMember(merchant, "kc-hoa", "STAFF", "ACTIVE", 1);
        jdbc.update("INSERT INTO merchant_member_stores (member_id, store_id, merchant_id) VALUES (?, ?, ?)", hoa, store,
                merchant);

        assign("kc-hoa");

        assertThat(count("SELECT count(*) FROM merchant_member_stores WHERE member_id = ?", hoa)).isZero();
        assertThat(row(hoa)).containsEntry("role", "OWNER").containsEntry("version", 2L);
    }

    @Test
    @DisplayName("two concurrent assignments: both succeed in turn; one ACTIVE OWNER at the end, the other REMOVED")
    void concurrentAssignments() throws Exception {
        UUID lan = insertMember(merchant, "kc-lan", "OWNER", "ACTIVE", 0);
        wal.changes();
        CountDownLatch go = new CountDownLatch(1);
        Future<OwnerAssignmentDto> a = pool.submit(() -> { Concurrency.await(go); return assign("kc-tuan"); });
        Future<OwnerAssignmentDto> b = pool.submit(() -> { Concurrency.await(go); return assign("kc-hoa"); });
        go.countDown();

        OwnerAssignmentDto ra = a.get(10, TimeUnit.SECONDS);
        OwnerAssignmentDto rb = b.get(10, TimeUnit.SECONDS);

        assertThat(ra.changed()).isTrue();
        assertThat(rb.changed()).isTrue();
        assertThat(count("SELECT count(*) FROM merchant_members WHERE role = 'OWNER' AND status = 'ACTIVE'")).isOne();
        assertThat(row(lan)).containsEntry("status", "REMOVED").containsEntry("version", 1L);
        // first call: Lan removed (v1) + its target inserted (v0); second: the first target removed (v1) + the second
        // target inserted (v0). The events are in commit order, so they say who went first.
        List<JsonNode> events = published();
        assertThat(events).hasSize(4);
        assertThat(events.get(0).get("memberId").asText()).isEqualTo(lan.toString());
        assertThat(events.get(0).get("status").asText()).isEqualTo("REMOVED");
        assertThat(events.get(0).get("version").asLong()).isEqualTo(1);
        String firstTarget = events.get(1).get("userId").asText();
        assertThat(events.get(1).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(events.get(1).get("version").asLong()).isZero();
        assertThat(events.get(2).get("userId").asText()).isEqualTo(firstTarget);
        assertThat(events.get(2).get("status").asText()).isEqualTo("REMOVED");
        assertThat(events.get(2).get("role").asText()).isEqualTo("OWNER");
        assertThat(events.get(2).get("version").asLong()).isEqualTo(1);
        String secondTarget = events.get(3).get("userId").asText();
        assertThat(secondTarget).isNotEqualTo(firstTarget).isIn("kc-tuan", "kc-hoa");
        assertThat(events.get(3).get("allStores").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT user_id FROM merchant_members WHERE role = 'OWNER' AND status = 'ACTIVE'",
                String.class)).isEqualTo(secondTarget);
    }

    @Test
    @DisplayName("the OWNER row held by another transaction past 2 s: MEMBER_BUSY, nothing written")
    void heldRowIsBusy() throws Exception {
        UUID lan = insertMember(merchant, "kc-lan", "OWNER", "ACTIVE", 0);
        CountDownLatch locked = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR UPDATE", lan);
            locked.countDown();
            Concurrency.sleep(3_000);
        }));
        Concurrency.await(locked);
        wal.changes();

        long start = System.nanoTime();
        assertThatThrownBy(() -> assign("kc-tuan")).isInstanceOf(MemberBusyException.class);
        assertThat((System.nanoTime() - start) / 1_000_000).isBetween(1_500L, 2_900L);
        holder.get(10, TimeUnit.SECONDS);

        assertThat(row(lan)).containsEntry("status", "ACTIVE").containsEntry("version", 0L);
        assertThat(count("SELECT count(*) FROM merchant_members")).isOne();
        assertThat(published()).isEmpty();
    }

    @Test
    @DisplayName("C-L1: a member insert of the same merchant never waits on the transfer's merchant lock (no deadlock)")
    void memberInsertDuringTransfer() throws Exception {
        UUID lan = insertMember(merchant, "kc-lan", "OWNER", "ACTIVE", 0);
        CountDownLatch shared = new CountDownLatch(1);
        CountDownLatch transferWaits = new CountDownLatch(1);
        // Connection 1: an A2-style accept: the creator (Lan) FOR SHARE, then inserts a member of the merchant.
        Future<Long> accept = pool.submit(() -> tx.execute(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR SHARE", lan);
            shared.countDown();
            Concurrency.await(transferWaits);
            long t0 = System.nanoTime();
            insertMember(merchant, "kc-hoa", "STAFF", "ACTIVE", 0);
            return (System.nanoTime() - t0) / 1_000_000;
        }));
        Concurrency.await(shared);
        // The transfer takes the merchant row (FOR NO KEY UPDATE), then waits for Lan's row.
        Future<OwnerAssignmentDto> transfer = pool.submit(() -> assign("kc-tuan"));
        Concurrency.awaitLockWait(jdbc, 1_500);
        transferWaits.countDown();

        assertThat(accept.get(5, TimeUnit.SECONDS)).as("insert ms").isLessThan(500);
        assertThat(transfer.get(5, TimeUnit.SECONDS).changed()).isTrue();
        assertThat(count("SELECT count(*) FROM merchant_members WHERE role = 'OWNER' AND status = 'ACTIVE' "
                + "AND user_id = 'kc-tuan'")).isOne();
    }

    @Test
    @DisplayName("the target's row is inserted by another transaction meanwhile: 409, old OWNER unchanged, no event")
    void targetInsertedMeanwhile() throws Exception {
        UUID lan = insertMember(merchant, "kc-lan", "OWNER", "ACTIVE", 2);
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> other = pool.submit(() -> tx.executeWithoutResult(s -> {
            insertMember(merchant, "kc-tuan", "STAFF", "ACTIVE", 0);
            inserted.countDown();
            Concurrency.await(commit);
        }));
        Concurrency.await(inserted);
        wal.changes();
        Future<OwnerAssignmentDto> transfer = pool.submit(() -> assign("kc-tuan"));
        Concurrency.awaitLockWait(jdbc, 1_500);   // the transfer's insert waits on the uncommitted unique key
        commit.countDown();
        other.get(5, TimeUnit.SECONDS);

        assertThatThrownBy(() -> transfer.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(OwnerConflictException.class);
        assertThat(row(lan)).containsEntry("status", "ACTIVE").containsEntry("version", 2L);
        assertThat(published()).isEmpty();
    }
}
