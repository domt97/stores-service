package com.dotran.oms.store.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.service.invitation.CreateInvitationService;
import com.dotran.oms.store.application.service.invitation.RevokeInvitationService;
import com.dotran.oms.store.application.service.member.AssignMerchantOwnerService;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Invitation writes against the other member writers: the acting member's FOR SHARE, the invitation row lock. */
@DisplayName("Invitation races")
class InvitationConcurrencyIT extends PostgresIT {

    @Autowired private CreateInvitationService create;
    @Autowired private RevokeInvitationService revoke;
    @Autowired private AssignMerchantOwnerService assign;
    private ExecutorService pool;
    private UUID m;
    private UUID lan;
    private UUID minh;
    private UUID q1;

    @BeforeEach
    void setUp() {
        pool = Executors.newFixedThreadPool(2);
        m = insertMerchant("PHO");
        lan = insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        minh = insertMember(m, "kc-minh", "MANAGER", "ACTIVE", 0);
        q1 = insertStore(m, "Q1");
        grantStore(minh, m, q1);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    private UUID invite(String user, List<UUID> stores) {
        return create.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", stores, UserId.of(user))).invitationId();
    }

    @Test
    @DisplayName("revoke vs revoke: both 200; the revoker recorded is one of the two")
    void revokeTwice() throws Exception {
        UUID inv = invite("kc-lan", List.of(q1));
        CountDownLatch go = new CountDownLatch(1);
        Future<String> a = pool.submit(() -> { Concurrency.await(go); return revoke.revoke(MerchantId.of(m), inv, UserId.of("kc-lan")); });
        Future<String> b = pool.submit(() -> { Concurrency.await(go); return revoke.revoke(MerchantId.of(m), inv, UserId.of("kc-minh")); });
        go.countDown();
        assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo("REVOKED");
        assertThat(b.get(10, TimeUnit.SECONDS)).isEqualTo("REVOKED");
        assertThat(jdbc.queryForObject("SELECT revoked_by_member_id FROM merchant_invitations WHERE id = ?", UUID.class,
                inv)).isIn(lan, minh);
    }

    @Test
    @DisplayName("M5: the actor is still ACTIVE when read, is removed while its invite waits on the row lock → 404, nothing written")
    void inviteWaitsOnRemoval() throws Exception {
        assertWaitsThenRefused(() -> invite("kc-lan", List.of()), lan);
        assertThat(count("SELECT count(*) FROM merchant_invitations")).isZero();
    }

    @Test
    @DisplayName("M5 for revoke: the MANAGER is removed while its revoke waits on its row lock → 404, invitation still PENDING")
    void revokeWaitsOnRemoval() throws Exception {
        UUID inv = invite("kc-minh", List.of(q1));
        assertWaitsThenRefused(() -> revoke.revoke(MerchantId.of(m), inv, UserId.of("kc-minh")), minh);
        assertThat(jdbc.queryForObject("SELECT status FROM merchant_invitations WHERE id = ?", String.class, inv))
                .isEqualTo("PENDING");
    }

    /**
     * Another transaction locks {@code member} FOR NO KEY UPDATE (as a transfer or an edit does), sets it REMOVED and
     * deletes its store rows, without committing; {@code write} reads the member as ACTIVE, waits on its FOR SHARE, and after the commit gets the
     * REMOVED row from Postgres → 404 "Merchant not found".
     */
    private void assertWaitsThenRefused(Runnable write, UUID member) throws Exception {
        CountDownLatch removed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> remover = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR NO KEY UPDATE", member);
            jdbc.update("UPDATE merchant_members SET status = 'REMOVED', version = version + 1 WHERE id = ?", member);
            // as a real removal does (D-A4): its store rows go in the same transaction
            jdbc.update("DELETE FROM merchant_member_stores WHERE member_id = ?", member);
            removed.countDown();
            Concurrency.await(commit);
        }));
        Concurrency.await(removed);
        Future<?> attempt = pool.submit(write);
        Concurrency.awaitLockWait(jdbc, 1_500);   // the write waits on the member's row lock
        commit.countDown();
        remover.get(5, TimeUnit.SECONDS);
        assertThatThrownBy(() -> attempt.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(MemberAccessNotFoundException.class)
                .cause().hasMessage("Merchant not found");
    }

    @Test
    @DisplayName("a transfer waits on an inviter's FOR SHARE; afterwards the old OWNER (now REMOVED) gets 404")
    void transferWaitsOnInviter() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR SHARE", lan);
            locked.countDown();
            Concurrency.await(release);
        }));
        Concurrency.await(locked);
        Future<?> transfer = pool.submit(() -> assign.assign(new AssignOwnerCmd(MerchantId.of(m), "kc-tuan",
                UserId.of("kc-admin"))));
        Concurrency.awaitLockWait(jdbc, 1_500);
        release.countDown();
        holder.get(5, TimeUnit.SECONDS);
        transfer.get(5, TimeUnit.SECONDS);

        assertThatThrownBy(() -> invite("kc-lan", List.of())).isInstanceOf(MemberAccessNotFoundException.class);
        assertThat(count("SELECT count(*) FROM merchant_invitations")).isZero();
    }

    @Test
    @DisplayName("the actor's row held FOR NO KEY UPDATE past 2 s (an edit or a transfer): 503 MEMBER_BUSY, nothing written")
    void actorHeld() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR NO KEY UPDATE", minh);
            locked.countDown();
            Concurrency.sleep(2_600);
        }));
        Concurrency.await(locked);
        assertThatThrownBy(() -> invite("kc-minh", List.of(q1))).isInstanceOf(MemberBusyException.class);
        holder.get(10, TimeUnit.SECONDS);
        assertThat(count("SELECT count(*) FROM merchant_invitations")).isZero();
    }

    @Test
    @DisplayName("two invites by one actor do not wait on each other (FOR SHARE / FOR SHARE)")
    void twoInvites() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR SHARE", minh);
            locked.countDown();
            Concurrency.await(release);
        }));
        Concurrency.await(locked);
        long t0 = System.nanoTime();
        invite("kc-minh", List.of(q1));
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(1_000);
        release.countDown();
        holder.get(5, TimeUnit.SECONDS);
    }
}
