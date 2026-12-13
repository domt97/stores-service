package com.dotran.oms.store.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto;
import com.dotran.oms.store.application.service.invitation.AcceptInvitationService;
import com.dotran.oms.store.application.service.invitation.CreateInvitationService;
import com.dotran.oms.store.application.service.invitation.RevokeInvitationService;
import com.dotran.oms.store.application.service.member.AssignMerchantOwnerService;
import com.dotran.oms.store.application.service.member.RepublishMemberSnapshotsService;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Accept against the other writers: one code twice, one user twice, revoke, transfer, republish, U12, deadlocks. */
@DisplayName("Invitation accept races")
class InvitationAcceptRaceIT extends PostgresIT {

    @Autowired private CreateInvitationService create;
    @Autowired private AcceptInvitationService accept;
    @Autowired private RevokeInvitationService revoke;
    @Autowired private AssignMerchantOwnerService assign;
    @Autowired private RepublishMemberSnapshotsService republish;
    private ExecutorService pool;
    private WalSlot wal;
    private UUID m;
    private UUID lan;
    private UUID minh;
    private UUID q1;

    @BeforeEach
    void setUp() {
        pool = Executors.newFixedThreadPool(3);
        wal = WalSlot.create(jdbc, "invitation_accept_race_it");
        m = insertMerchant("PHO");
        lan = insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        minh = insertMember(m, "kc-minh", "MANAGER", "ACTIVE", 0);
        q1 = insertStore(m, "Q1");
        grantStore(minh, m, q1);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        wal.drop();
    }

    private String invite(String by, List<UUID> stores) {
        return create.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", stores, UserId.of(by))).code();
    }

    private AcceptedInvitationDto accept(String code, String user) {
        return accept.accept(new AcceptInvitationCmd(code, UserId.of(user)));
    }

    private long snapshots() {
        return wal.changes().stream().filter(c -> c.isOutbox() && c.op().equals("INSERT")).count();
    }

    /** Runs both at once; returns the two outcomes (the result, or the exception). */
    private List<Object> together(Callable<Object> a, Callable<Object> b) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        Future<Object> fa = pool.submit(() -> { Concurrency.await(go); try { return a.call(); } catch (Exception e) { return e; } });
        Future<Object> fb = pool.submit(() -> { Concurrency.await(go); try { return b.call(); } catch (Exception e) { return e; } });
        go.countDown();
        return List.of(fa.get(10, TimeUnit.SECONDS), fb.get(10, TimeUnit.SECONDS));
    }

    private static String code(Object outcome) {
        return outcome instanceof MemberConflictException c ? c.getCode() : outcome.getClass().getSimpleName();
    }

    @Test
    @DisplayName("two users, one code: one member, the other 409 INVITATION_USED, one snapshot")
    void twoUsersOneCode() throws Exception {
        String c = invite("kc-lan", List.of());
        wal.changes();
        List<Object> r = together(() -> accept(c, "kc-hoa"), () -> accept(c, "kc-tuan"));
        assertThat(r).filteredOn(o -> o instanceof AcceptedInvitationDto).hasSize(1);
        assertThat(r).filteredOn(o -> o instanceof MemberConflictException).extracting(InvitationAcceptRaceIT::code)
                .containsExactly("INVITATION_USED");
        assertThat(snapshots()).isOne();
    }

    @Test
    @DisplayName("one user, two invitations, no row yet: one member, the other 409 ALREADY_MEMBER (23505), its invitation PENDING")
    void oneUserTwoInvitations() throws Exception {
        String a = invite("kc-lan", List.of());
        String b = invite("kc-minh", List.of(q1));
        List<Object> r = together(() -> accept(a, "kc-hoa"), () -> accept(b, "kc-hoa"));
        assertThat(r).filteredOn(o -> o instanceof AcceptedInvitationDto).hasSize(1);
        assertThat(r).filteredOn(o -> o instanceof MemberConflictException).extracting(InvitationAcceptRaceIT::code)
                .containsExactly("ALREADY_MEMBER");
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-hoa'")).isOne();
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isOne();
    }

    @Test
    @DisplayName("one user (a REMOVED ex-OWNER), two invitations: one rejoin, the other 409 ALREADY_MEMBER")
    void removedUserTwoInvitations() throws Exception {
        insertMember(m, "kc-old", "OWNER", "REMOVED", 2);
        String a = invite("kc-lan", List.of());
        String b = invite("kc-minh", List.of(q1));
        List<Object> r = together(() -> accept(a, "kc-old"), () -> accept(b, "kc-old"));
        assertThat(r).filteredOn(o -> o instanceof AcceptedInvitationDto).hasSize(1);
        assertThat(r).filteredOn(o -> o instanceof MemberConflictException).extracting(InvitationAcceptRaceIT::code)
                .containsExactly("ALREADY_MEMBER");
        assertThat(count("SELECT version FROM merchant_members WHERE user_id = 'kc-old'")).isEqualTo(3);
    }

    @Test
    @DisplayName("accept vs revoke: exactly one wins; the invitation ends ACCEPTED with a member, or REVOKED without")
    void acceptVsRevoke() throws Exception {
        String c = invite("kc-lan", List.of());
        UUID inv = jdbc.queryForObject("SELECT id FROM merchant_invitations", UUID.class);
        List<Object> r = together(() -> accept(c, "kc-hoa"), () -> revoke.revoke(MerchantId.of(m), inv, UserId.of("kc-lan")));
        String status = jdbc.queryForObject("SELECT status FROM merchant_invitations", String.class);
        if (status.equals("ACCEPTED")) {
            assertThat(code(r.get(1))).as("the revoke lost").isEqualTo("INVITATION_USED");
        } else {
            assertThat(r.get(0)).as("the accept lost").isInstanceOf(
                    com.dotran.oms.store.domain.exception.MemberAccessNotFoundException.class);
        }
        assertThat(status).isIn("ACCEPTED", "REVOKED");
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-hoa'"))
                .isEqualTo(status.equals("ACCEPTED") ? 1 : 0);
    }

    /**
     * Another transaction locks the creator FOR NO KEY UPDATE and changes it ({@code change}), uncommitted; the accept is
     * started and seen waiting on the creator's row; the change commits; the accept then sees it.
     */
    private Object acceptWhileCreatorChanges(String c, UUID creator, String change) throws Exception {
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> writer = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR NO KEY UPDATE", creator);
            jdbc.update(change, creator);
            changed.countDown();
            Concurrency.await(commit);
        }));
        Concurrency.await(changed);
        Future<Object> attempt = pool.submit(() -> { try { return accept(c, "kc-hoa"); } catch (Exception e) { return e; } });
        Concurrency.awaitLockWait(jdbc, 1_500);
        commit.countDown();
        writer.get(5, TimeUnit.SECONDS);
        return attempt.get(5, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("U12: the OWNER takes Q1 from the creator while the accept waits on the creator's lock → 409 INVITATION_INVALID, nothing written")
    void creatorShrinksWhileAccepting() throws Exception {
        String c = invite("kc-minh", List.of(q1));
        wal.changes();
        Object r = acceptWhileCreatorChanges(c, minh, "DELETE FROM merchant_member_stores WHERE member_id = ?");
        assertThat(code(r)).isEqualTo("INVITATION_INVALID");
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isOne();
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-hoa'")).isZero();
        assertThat(snapshots()).isZero();
    }

    @Test
    @DisplayName("the creator is removed (as a transfer does) while the accept waits → 409 INVITATION_INVALID, nothing written")
    void creatorRemovedWhileAccepting() throws Exception {
        String c = invite("kc-lan", List.of());
        wal.changes();
        Object r = acceptWhileCreatorChanges(c, lan,
                "UPDATE merchant_members SET status = 'REMOVED', version = version + 1 WHERE id = ?");
        assertThat(code(r)).isEqualTo("INVITATION_INVALID");
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-hoa'")).isZero();
        assertThat(snapshots()).isZero();
    }

    @Test
    @DisplayName("accept and a transfer of the creator at once: both answer, and either order ends consistent")
    void acceptAndTransferTogether() throws Exception {
        String c = invite("kc-lan", List.of());
        wal.changes();
        List<Object> r = together(() -> accept(c, "kc-hoa"),
                () -> assign.assign(new AssignOwnerCmd(MerchantId.of(m), "kc-tuan", UserId.of("kc-admin"))));
        assertThat(r.get(1)).as("the transfer always succeeds").isInstanceOf(
                com.dotran.oms.store.application.dto.member.OwnerAssignmentDto.class);
        assertThat(jdbc.queryForObject("SELECT status FROM merchant_members WHERE id = ?", String.class, lan))
                .isEqualTo("REMOVED");
        assertThat(jdbc.queryForObject("SELECT user_id FROM merchant_members WHERE role = 'OWNER' AND status = 'ACTIVE'",
                String.class)).isEqualTo("kc-tuan");
        if (r.get(0) instanceof AcceptedInvitationDto) {
            // accept first: Hoa joined before Lan lost the OWNER role
            assertThat(jdbc.queryForObject("SELECT role || '/' || status FROM merchant_members WHERE user_id = 'kc-hoa'",
                    String.class)).isEqualTo("STAFF/ACTIVE");
        } else {
            // transfer first: Lan could no longer create it (U12)
            assertThat(code(r.get(0))).isEqualTo("INVITATION_INVALID");
            assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-hoa'")).isZero();
            assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isOne();
        }
        // the deterministic waits are proven separately: creatorRemovedWhileAccepting (accept waits on the transfer)
        // and InvitationConcurrencyIT.transferWaitsOnInviter (a transfer waits on a FOR SHARE)
    }

    @Test
    @DisplayName("the same user's row is inserted meanwhile: the accept's insert waits on the unique key, then 23505 on uk_merchant_members_merchant_user → 409 ALREADY_MEMBER, nothing written")
    void uniqueKeyRace() throws Exception {
        String c = invite("kc-lan", List.of());
        wal.changes();
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> other = pool.submit(() -> tx.executeWithoutResult(s -> {
            insertMember(m, "kc-hoa", "STAFF", "ACTIVE", 0);
            inserted.countDown();
            Concurrency.await(commit);
        }));
        Concurrency.await(inserted);
        Future<Object> attempt = pool.submit(() -> { try { return accept(c, "kc-hoa"); } catch (Exception e) { return e; } });
        Concurrency.awaitLockWait(jdbc, 1_500);   // waits on the uncommitted unique key
        commit.countDown();
        other.get(5, TimeUnit.SECONDS);
        assertThat(code(attempt.get(5, TimeUnit.SECONDS))).isEqualTo("ALREADY_MEMBER");
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isOne();
        assertThat(snapshots()).isZero();
    }

    @Test
    @DisplayName("two accepts with creator and accepter swapped, in both id orders: no deadlock")
    void swappedNoDeadlock() throws Exception {
        for (boolean creatorFirst : new boolean[]{true, false}) {
            jdbc.execute("TRUNCATE TABLE merchant_invitation_stores, merchant_invitations, merchant_member_stores, merchant_members");
            UUID low = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID high = UUID.fromString("ffffffff-0000-0000-0000-000000000001");
            UUID a = creatorFirst ? low : high;
            UUID b = creatorFirst ? high : low;
            // a: the OWNER; b: a MANAGER of Q1 who invites, then is removed (its store rows go with it, D-A4).
            insertMember(a, m, "kc-a", "OWNER", "ACTIVE", 0);
            insertMember(b, m, "kc-b", "MANAGER", "ACTIVE", 0);
            grantStore(b, m, q1);
            String fromA = invite("kc-a", List.of());
            String fromB = invite("kc-b", List.of(q1));
            jdbc.update("DELETE FROM merchant_member_stores WHERE member_id = ?", b);
            jdbc.update("UPDATE merchant_members SET status = 'REMOVED', version = 1 WHERE id = ?", b);
            // accept 1: creator a (SHARE), accepter b (NO KEY UPDATE); accept 2: creator b (SHARE), accepter a (NO KEY
            // UPDATE). Both lock the two rows in the same id order, so one waits and neither deadlocks.
            List<Object> r = together(() -> accept(fromA, "kc-b"), () -> accept(fromB, "kc-a"));
            assertThat(r).as("no 40P01 / 503 / 500: " + r)
                    .noneMatch(o -> o instanceof Exception e && !(e instanceof MemberConflictException));
            // accept 1 (b joins a's invitation) succeeds, or 409; accept 2's creator b is REMOVED, or after accept 1 a
            // STAFF without stores, so it is never valid
            assertThat(r.get(0) instanceof AcceptedInvitationDto || r.get(0) instanceof MemberConflictException).isTrue();
            assertThat(code(r.get(1))).isIn("INVITATION_INVALID", "ALREADY_MEMBER");
        }
    }

    @Test
    @DisplayName("accept vs republish of the accepter: both succeed, versions strictly increase, two snapshots")
    void acceptVsRepublish() throws Exception {
        UUID old = insertMember(m, "kc-old", "STAFF", "REMOVED", 5);
        String c = invite("kc-lan", List.of());
        wal.changes();
        together(() -> accept(c, "kc-old"),
                () -> republish.republish(new RepublishMembersCmd(MerchantId.of(m), null, UserId.of("kc-admin"))));
        assertThat(jdbc.queryForObject("SELECT status FROM merchant_members WHERE id = ?", String.class, old))
                .isEqualTo("ACTIVE");
        assertThat(count("SELECT version FROM merchant_members WHERE id = ?", old)).isEqualTo(7);
        List<Long> versions = wal.changes().stream().filter(ch -> ch.isOutbox() && ch.op().equals("INSERT"))
                .map(ch -> ch.payload()).filter(p -> p.contains(old.toString()))
                .map(p -> Long.parseLong(p.replaceAll(".*\"version\": ?(\\d+).*", "$1"))).toList();
        assertThat(versions).as("two snapshots, in commit order").containsExactly(6L, 7L);
    }

    @Test
    @DisplayName("the accepter's row held past 2 s: 503 MEMBER_BUSY, nothing written, the invitation PENDING")
    void busy() throws Exception {
        UUID old = insertMember(m, "kc-old", "STAFF", "REMOVED", 1);
        String c = invite("kc-lan", List.of());
        CountDownLatch locked = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR UPDATE", old);
            locked.countDown();
            Concurrency.sleep(2_600);
        }));
        Concurrency.await(locked);
        assertThatThrownBy(() -> accept(c, "kc-old")).isInstanceOf(MemberBusyException.class);
        holder.get(10, TimeUnit.SECONDS);
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isOne();
    }
}
