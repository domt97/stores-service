package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.RepublishResultDto;
import com.dotran.oms.store.application.service.member.RepublishMemberSnapshotsService;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Republish: version + 1 per member, one event each, the author kept, and a busy member never skipped. */
@DisplayName("Republish member snapshots")
class RepublishIT extends PostgresIT {

    private static final UserId ADMIN = UserId.of("kc-admin");
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    @Autowired private RepublishMemberSnapshotsService service;
    private WalSlot wal;
    private ExecutorService pool;

    @BeforeEach
    void setUp() {
        UUID m = insertMerchant("PHO");
        insertMember(A, m, "kc-a", "OWNER", "ACTIVE", 1);
        insertMember(B, m, "kc-b", "OWNER", "REMOVED", 2);
        insertMember(C, insertMerchant("BUN"), "kc-c", "OWNER", "ACTIVE", 0);
        wal = WalSlot.create(jdbc, "republish_it");
        pool = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        wal.drop();
    }

    private long outboxInserts() {
        return wal.changes().stream().filter(c -> c.isOutbox() && c.op().equals("INSERT")).count();
    }

    private Future<?> hold(UUID member) {
        CountDownLatch locked = new CountDownLatch(1);
        Future<?> f = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR UPDATE", member);
            locked.countDown();
            Concurrency.sleep(2_600);
        }));
        Concurrency.await(locked);
        return f;
    }

    @Test
    @DisplayName("all members: version + 1, author unchanged, one event each, done")
    void all() {
        RepublishResultDto result = service.republish(new RepublishMembersCmd(null, null, ADMIN));

        assertThat(result).isEqualTo(new RepublishResultDto(3, null, false));
        assertThat(count("SELECT version FROM merchant_members WHERE id = ?", A)).isEqualTo(2);
        assertThat(count("SELECT version FROM merchant_members WHERE id = ?", B)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT updated_by_user_id FROM merchant_members WHERE id = ?", String.class, A))
                .isEqualTo("kc-a");
        assertThat(outboxInserts()).isEqualTo(3);
    }

    @Test
    @DisplayName("a held member stops the call before it (busy, cursor = last published); the next call publishes it")
    void heldMember() throws Exception {
        Future<?> holder = hold(B);

        RepublishResultDto first = service.republish(new RepublishMembersCmd(null, null, ADMIN));
        assertThat(first).isEqualTo(new RepublishResultDto(1, A, true));
        holder.get(10, TimeUnit.SECONDS);

        RepublishResultDto second = service.republish(new RepublishMembersCmd(null, first.nextCursor(), ADMIN));
        assertThat(second).isEqualTo(new RepublishResultDto(2, null, false));
        assertThat(count("SELECT version FROM merchant_members WHERE id = ?", B)).isEqualTo(3);
        assertThat(outboxInserts()).isEqualTo(3);
    }

    @Test
    @DisplayName("the first member held: nothing published, the cursor stays the request's after, busy (never 'done')")
    void heldFirst() throws Exception {
        Future<?> holder = hold(A);

        RepublishResultDto result = service.republish(new RepublishMembersCmd(null, null, ADMIN));

        assertThat(result).isEqualTo(new RepublishResultDto(0, null, true));
        holder.get(10, TimeUnit.SECONDS);
        assertThat(outboxInserts()).isZero();
    }
}
