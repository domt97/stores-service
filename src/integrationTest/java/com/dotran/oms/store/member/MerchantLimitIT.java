package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.service.member.AssignMerchantOwnerService;
import com.dotran.oms.store.application.service.merchant.CreateMerchantService;
import com.dotran.oms.store.domain.exception.MerchantCodeAlreadyExistsException;
import com.dotran.oms.store.domain.exception.MerchantLimitReachedException;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** At most 5 registered merchants per account (BR-MER-11) against Postgres: the count, what gives a place back, races. */
@DisplayName("Merchant limit per account")
class MerchantLimitIT extends PostgresIT {

    private static final String LAN = "kc-lan";

    @Autowired private CreateMerchantService service;
    @Autowired private AssignMerchantOwnerService transfer;
    private ExecutorService pool;

    @BeforeEach
    void setUp() {
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        jdbc.execute("DROP TRIGGER IF EXISTS fail_outbox ON outbox_events");
    }

    private String register(String user, String code) {
        return service.create(CreateMerchantCmd.builder().code(code).name(code).registrant(UserId.of(user)).build())
                .getCode();
    }

    private int registered(String user) {
        return count("SELECT coalesce(max(registered), 0) FROM merchant_registration_counters WHERE user_id = ?", user);
    }

    private void given(String user, int registered) {
        jdbc.update("INSERT INTO merchant_registration_counters (user_id, registered) VALUES (?, ?)", user, registered);
    }

    @Test
    @DisplayName("five pass; the sixth writes nothing and publishes nothing; another account is not affected")
    void sixthIsRefused() {
        for (int i = 1; i <= 5; i++) {
            register(LAN, "L" + i);
            assertThat(registered(LAN)).isEqualTo(i);
        }
        WalSlot wal = WalSlot.create(jdbc, "merchant_limit_it");
        try {
            assertThatThrownBy(() -> register(LAN, "L6")).isInstanceOf(MerchantLimitReachedException.class)
                    .hasMessage("You can register at most 5 merchants");
            assertThat(wal.changes()).isEmpty();
        } finally {
            wal.drop();
        }

        assertThat(registered(LAN)).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM merchants")).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM merchant_members")).isEqualTo(5);
        assertThat(register("kc-minh", "M1")).isEqualTo("M1");
        assertThat(registered("kc-minh")).isEqualTo(1);
    }

    @Test
    @DisplayName("the fifth registration sent again → the code is taken, not the limit")
    void repeatOfTheFifth() {
        given(LAN, 4);
        register(LAN, "L5");

        assertThatThrownBy(() -> register(LAN, "L5")).isInstanceOf(MerchantCodeAlreadyExistsException.class);
        assertThat(registered(LAN)).isEqualTo(5);
    }

    @Test
    @DisplayName("an account beyond the limit from before it stays as it is and cannot add one")
    void beyondTheLimit() {
        given(LAN, 7);

        assertThatThrownBy(() -> register(LAN, "L8")).isInstanceOf(MerchantLimitReachedException.class);
        assertThat(registered(LAN)).isEqualTo(7);
    }

    @Test
    @DisplayName("a registration that fails after the count (the outbox is down) uses no place")
    void failureGivesThePlaceBack() {
        jdbc.execute("CREATE OR REPLACE FUNCTION fail_outbox() RETURNS trigger AS $$ BEGIN "
                + "RAISE EXCEPTION 'outbox down'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER fail_outbox BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION fail_outbox()");

        assertThatThrownBy(() -> register(LAN, "L1")).isInstanceOf(RuntimeException.class);

        assertThat(count("SELECT count(*) FROM merchant_registration_counters")).isZero();
    }

    @Test
    @DisplayName("a transfer by the admin neither uses nor frees a place")
    void transferChangesNothing() {
        register(LAN, "L1");
        String merchant = jdbc.queryForObject("SELECT id::text FROM merchants", String.class);

        transfer.assign(new AssignOwnerCmd(MerchantId.of(java.util.UUID.fromString(merchant)), "kc-minh",
                UserId.of("kc-admin")));

        assertThat(registered(LAN)).isEqualTo(1);
        assertThat(registered("kc-minh")).isZero();
    }

    @Test
    @DisplayName("two at once at 4: the second waits for the first, then is refused")
    void parallelAtTheLimit() throws Exception {
        given(LAN, 4);

        Future<String> second = whileRegistering("L5", false, () -> register(LAN, "L6"));

        assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(MerchantLimitReachedException.class);
        assertThat(registered(LAN)).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM merchants")).isEqualTo(1);
    }

    @Test
    @DisplayName("two at once at 4 and the first rolls back: the second takes the place")
    void parallelWithRollback() throws Exception {
        given(LAN, 4);

        Future<String> second = whileRegistering("L5", true, () -> register(LAN, "L6"));

        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("L6");
        assertThat(registered(LAN)).isEqualTo(5);
    }

    @Test
    @DisplayName("the first two registrations of an account at once: both pass and both count")
    void parallelFirst() throws Exception {
        Future<String> second = whileRegistering("L1", false, () -> register(LAN, "L2"));

        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("L2");
        assertThat(registered(LAN)).isEqualTo(2);
    }

    @Test
    @DisplayName("two accounts take the same new code at once: the loser gets the code taken and keeps its place")
    void sameCodeAtOnce() throws Exception {
        Future<String> minh = whileRegistering("TEA", false, () -> register("kc-minh", "TEA"));

        assertThatThrownBy(() -> minh.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(MerchantCodeAlreadyExistsException.class);
        assertThat(registered("kc-minh")).isZero();
        assertThat(registered(LAN)).isEqualTo(1);
    }

    @Test
    @DisplayName("the table's own checks, by name")
    void checks() {
        assertThatThrownBy(() -> given(LAN, 0)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_merchant_registration_counters_registered");
        assertThatThrownBy(() -> given("", 1)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_merchant_registration_counters_user");
        assertThatCode(() -> given("x".repeat(255), 1)).doesNotThrowAnyException();
    }

    /** Runs {@code other} while Lan's registration of {@code code} is done but not committed, and seen to wait on it. */
    private Future<String> whileRegistering(String code, boolean rollback, java.util.concurrent.Callable<String> other)
            throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        Future<?> first = pool.submit(() -> holding().executeWithoutResult(status -> {
            register(LAN, code);
            done.countDown();
            Concurrency.await(end);
            if (rollback) {
                status.setRollbackOnly();
            }
        }));
        Concurrency.await(done);
        Future<String> second = pool.submit(other);
        try {
            Concurrency.awaitLockWait(jdbc, 5_000);
        } finally {
            end.countDown();
        }
        first.get(10, TimeUnit.SECONDS);
        return second;
    }
}
