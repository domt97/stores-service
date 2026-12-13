package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.application.service.invitation.AcceptInvitationService;
import com.dotran.oms.store.application.service.invitation.CreateInvitationService;
import com.dotran.oms.store.application.service.member.AssignMerchantOwnerService;
import com.dotran.oms.store.application.service.member.EditMemberService;
import com.dotran.oms.store.application.service.member.RemoveMemberService;
import com.dotran.oms.store.application.service.member.RepublishMemberSnapshotsService;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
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

/**
 * Member edit and remove against the other writers. Every test names the side that <b>holds</b> its locks (a raw
 * {@code FOR NO KEY UPDATE} writer, or a real service run inside a {@link #holding()} transaction kept open on a latch)
 * and the side that <b>waits</b>, confirms the wait in {@code pg_locks} ({@link Concurrency#awaitLockWait}), then
 * releases the holder. Member ids are chosen low ("0…") or high ("f…") where the lock order matters, so both orders run.
 */
@DisplayName("Member edit and remove races")
class MemberEditRaceIT extends PostgresIT {

    @Autowired private EditMemberService edit;
    @Autowired private RemoveMemberService remove;
    @Autowired private AssignMerchantOwnerService assign;
    @Autowired private RepublishMemberSnapshotsService republish;
    @Autowired private CreateInvitationService invitations;
    @Autowired private AcceptInvitationService accept;
    private ExecutorService pool;
    private WalSlot wal;
    private UUID m;
    private UUID lan;
    private UUID minh;
    private UUID hoa;
    private UUID q1;
    private UUID q2;
    private int merchants;

    @BeforeEach
    void setUp() {
        pool = Executors.newFixedThreadPool(3);
        wal = WalSlot.create(jdbc, "member_edit_race_it");
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        wal.drop();
    }

    private static UUID low() {
        return UUID.fromString("0" + UUID.randomUUID().toString().substring(1));
    }

    private static UUID high() {
        return UUID.fromString("f" + UUID.randomUUID().toString().substring(1));
    }

    /**
     * A fresh merchant: OWNER Lan ("1…"); MANAGER Minh {Q1,Q2}; STAFF Hoa {Q1}; Minh "0…" and Hoa "f…" when
     * {@code minhFirst}, else the other way round. So with {@code minhFirst}, Hoa is the only member after Lan.
     */
    private void merchant(boolean minhFirst) {
        m = insertMerchant("M" + (++merchants));
        q1 = insertStore(m, "Q1");
        q2 = insertStore(m, "Q2");
        lan = UUID.fromString("1" + UUID.randomUUID().toString().substring(1)); // between low and high
        insertMember(lan, m, "kc-lan", "OWNER", "ACTIVE", 0);
        minh = minhFirst ? low() : high();
        hoa = minhFirst ? high() : low();
        insertMember(minh, m, "kc-minh", "MANAGER", "ACTIVE", 0);
        grantStore(minh, m, q1);
        grantStore(minh, m, q2);
        insertMember(hoa, m, "kc-hoa", "STAFF", "ACTIVE", 0);
        grantStore(hoa, m, q1);
        wal.changes();
    }

    private MemberDto edit(String by, UUID target, String role, List<UUID> stores, long version) {
        return edit.edit(new EditMemberCmd(MerchantId.of(m), MerchantMemberId.of(target), role, stores, version,
                UserId.of(by)));
    }

    private RemovedMemberDto remove(String by, UUID target) {
        return remove.remove(MerchantId.of(m), MerchantMemberId.of(target), UserId.of(by));
    }

    /** The outcome of {@code work} on another thread: its result, or the exception it threw. */
    private Future<Object> attempt(Callable<Object> work) {
        return pool.submit(() -> {
            try {
                return work.call();
            } catch (Exception e) {
                return e;
            }
        });
    }

    /** Runs {@code work} in a held transaction: {@code ran} counts down after it, the commit waits for {@code release}. */
    private Future<Object> hold(Callable<Object> work, CountDownLatch ran, CountDownLatch release) {
        return pool.submit(() -> holding().execute(s -> {
            try {
                Object result = work.call();
                ran.countDown();
                Concurrency.await(release);
                return result;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    /** A raw writer: locks {@code member} FOR NO KEY UPDATE, runs {@code changes} on it, holds until {@code release}. */
    private Future<Object> rawHold(UUID member, CountDownLatch ran, CountDownLatch release, String... changes) {
        return hold(() -> {
            jdbc.queryForList("SELECT 1 FROM merchant_members WHERE id = ? FOR NO KEY UPDATE", member);
            for (String change : changes) {
                jdbc.update(change, member);
            }
            return null;
        }, ran, release);
    }

    /** Holder first, the waiter seen waiting, then the holder commits; returns {holder's result, waiter's outcome}. */
    private List<Object> holdThenWait(Future<Object> holder, CountDownLatch ran, CountDownLatch release,
                                      Callable<Object> waiter) throws Exception {
        Concurrency.await(ran);
        Future<Object> waiting = attempt(waiter);
        Concurrency.awaitLockWait(jdbc, 1_500);
        assertThat(waiting.isDone()).as("the waiter must be blocked while the holder is open").isFalse();
        release.countDown();
        Object held = holder.get(5, TimeUnit.SECONDS);
        return java.util.Arrays.asList(held, waiting.get(5, TimeUnit.SECONDS));
    }

    private String row(UUID member) {
        return jdbc.queryForObject("SELECT role || '/' || status || '/' || version FROM merchant_members WHERE id = ?",
                String.class, member);
    }

    private List<UUID> stores(UUID member) {
        return jdbc.queryForList("SELECT store_id FROM merchant_member_stores WHERE member_id = ?", UUID.class, member);
    }

    /** The {@code version}s of the snapshots of {@code member} in the WAL, in commit order (reading consumes them). */
    private List<Long> versions(UUID member) {
        return wal.changes().stream().filter(ch -> ch.isOutbox() && ch.op().equals("INSERT"))
                .map(ch -> ch.payload()).filter(p -> p.contains("\"memberId\": \"" + member) || p.contains("\"memberId\":\"" + member))
                .map(p -> Long.parseLong(p.replaceAll(".*\"version\": ?(\\d+).*", "$1"))).toList();
    }

    private static String code(Object outcome) {
        return outcome instanceof MemberConflictException c ? c.getCode() : outcome.getClass().getSimpleName();
    }

    @Test
    @DisplayName("M5 order A (both id orders): a raw writer holds Minh and removes / demotes / shrinks him; Minh's edit of Hoa waits on its FOR SHARE → 404 / 403 / 404, Hoa untouched")
    void m5ActorChangedFirst() throws Exception {
        record Case(String[] sql, Class<?> outcome, String message) {
        }
        List<Case> cases = List.of(
                new Case(new String[]{"UPDATE merchant_members SET status = 'REMOVED', version = version + 1 WHERE id = ?",
                        "DELETE FROM merchant_member_stores WHERE member_id = ?"},
                        MemberAccessNotFoundException.class, "Merchant not found"),
                new Case(new String[]{"UPDATE merchant_members SET role = 'STAFF', version = version + 1 WHERE id = ?"},
                        ForbiddenException.class, null),
                new Case(new String[]{"DELETE FROM merchant_member_stores WHERE member_id = ? AND store_id IN "
                        + "(SELECT id FROM stores WHERE code = 'Q1')"},
                        MemberAccessNotFoundException.class, "Member not found"));
        for (boolean minhFirst : new boolean[]{true, false}) {
            for (Case c : cases) {
                merchant(minhFirst);
                CountDownLatch ran = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                List<Object> r = holdThenWait(rawHold(minh, ran, release, c.sql()), ran, release,
                        () -> edit("kc-minh", hoa, "STAFF", List.of(q1, q2), 0));
                assertThat(r.get(1)).as("minhFirst=" + minhFirst).isInstanceOf(c.outcome());
                if (c.message() != null) {
                    assertThat((Throwable) r.get(1)).hasMessage(c.message());
                }
                assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/0");
                assertThat(stores(hoa)).containsExactly(q1);
                assertThat(versions(hoa)).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("M5 order B (both id orders): Minh's real edit of Hoa holds Minh FOR SHARE; the OWNER's edit of Minh waits, then applies to the committed state")
    void m5ActorActsFirst() throws Exception {
        for (boolean minhFirst : new boolean[]{true, false}) {
            merchant(minhFirst);
            CountDownLatch ran = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            List<Object> r = holdThenWait(hold(() -> edit("kc-minh", hoa, "STAFF", List.of(q2), 0), ran, release),
                    ran, release, () -> edit("kc-lan", minh, "MANAGER", List.of(q2), 0));
            assertThat(r.get(0)).isInstanceOf(MemberDto.class);
            assertThat(r.get(1)).as("minhFirst=" + minhFirst).isInstanceOf(MemberDto.class);
            assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/1");
            assertThat(stores(hoa)).containsExactly(q2);
            assertThat(row(minh)).isEqualTo("MANAGER/ACTIVE/1");
            assertThat(stores(minh)).containsExactly(q2);
        }
    }

    @Test
    @DisplayName("a transfer making Hoa the OWNER holds Lan and Hoa; Lan's edit of Hoa waits → 404 (Lan is REMOVED now), nothing written by the edit")
    void editVsTransfer() throws Exception {
        merchant(true);
        CountDownLatch ran = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Object> r = holdThenWait(hold(() -> assign.assign(new AssignOwnerCmd(MerchantId.of(m), "kc-hoa",
                UserId.of("kc-admin"))), ran, release), ran, release,
                () -> edit("kc-lan", hoa, "STAFF", List.of(q1, q2), 0));
        assertThat(r.get(1)).isInstanceOf(MemberAccessNotFoundException.class);
        assertThat((Throwable) r.get(1)).hasMessage("Merchant not found");
        assertThat(row(hoa)).isEqualTo("OWNER/ACTIVE/1");
        assertThat(row(lan)).isEqualTo("OWNER/REMOVED/1");
        assertThat(versions(hoa)).containsExactly(1L);
    }

    @Test
    @DisplayName("end-to-end U12: the OWNER's real edit shrinking Minh is held; an accept of Minh's Q1 invitation waits on Minh → 409 INVITATION_INVALID, PENDING, no member")
    void u12EditFirst() throws Exception {
        merchant(true);
        String code = invitations.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", List.of(q1),
                UserId.of("kc-minh"))).code();
        wal.changes();
        CountDownLatch ran = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Object> r = holdThenWait(hold(() -> edit("kc-lan", minh, "MANAGER", List.of(q2), 0), ran, release),
                ran, release, () -> accept.accept(new AcceptInvitationCmd(code, UserId.of("kc-tuan"))));
        assertThat(code(r.get(1))).isEqualTo("INVITATION_INVALID");
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isOne();
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-tuan'")).isZero();
        List<String> published = wal.changes().stream().filter(ch -> ch.isOutbox() && ch.op().equals("INSERT"))
                .map(ch -> ch.payload()).toList();
        assertThat(published).as("only the edit's snapshot of Minh").singleElement()
                .satisfies(p -> assertThat(p).contains(minh.toString()).doesNotContain("kc-tuan"));
    }

    @Test
    @DisplayName("U12, accept held first: the accept holds Minh FOR SHARE; the OWNER's edit of Minh waits, then applies; both written")
    void u12AcceptFirst() throws Exception {
        merchant(true);
        String code = invitations.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", List.of(q1),
                UserId.of("kc-minh"))).code();
        wal.changes();
        CountDownLatch ran = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Object> r = holdThenWait(hold(() -> accept.accept(new AcceptInvitationCmd(code, UserId.of("kc-tuan"))),
                ran, release), ran, release, () -> edit("kc-lan", minh, "MANAGER", List.of(q2), 0));
        assertThat(r.get(1)).isInstanceOf(MemberDto.class);
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'ACCEPTED'")).isOne();
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id = 'kc-tuan' AND status = 'ACTIVE'")).isOne();
        assertThat(row(minh)).isEqualTo("MANAGER/ACTIVE/1");
    }

    @Test
    @DisplayName("two edits of Hoa: the first held; an identical second waits → 200 nothing written; a different second waits → 409 MEMBER_CHANGED")
    void twoEdits() throws Exception {
        for (boolean identical : new boolean[]{true, false}) {
            merchant(true);
            CountDownLatch ran = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            List<UUID> second = identical ? List.of(q1, q2) : List.of(q2);
            List<Object> r = holdThenWait(hold(() -> edit("kc-lan", hoa, "STAFF", List.of(q1, q2), 0), ran, release),
                    ran, release, () -> edit("kc-lan", hoa, "STAFF", second, 0));
            if (identical) {
                assertThat(r.get(1)).isInstanceOf(MemberDto.class);
                assertThat(((MemberDto) r.get(1)).version()).isEqualTo(1);
            } else {
                assertThat(code(r.get(1))).isEqualTo("MEMBER_CHANGED");
            }
            assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/1");
            assertThat(stores(hoa)).containsExactlyInAnyOrder(q1, q2);
            assertThat(versions(hoa)).containsExactly(1L);
        }
    }

    @Test
    @DisplayName("edit vs republish: a raw lock-and-bump (as republish) holds Hoa → a different edit waits → 409; the edit held first → republish waits, then publishes the edited state (versions 1, 2)")
    void editVsRepublish() throws Exception {
        merchant(true);
        CountDownLatch ran = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Object> r = holdThenWait(rawHold(hoa, ran, release,
                        "UPDATE merchant_members SET version = version + 1 WHERE id = ?"), ran, release,
                () -> edit("kc-lan", hoa, "STAFF", List.of(q1, q2), 0));
        assertThat(code(r.get(1))).isEqualTo("MEMBER_CHANGED");
        assertThat(stores(hoa)).containsExactly(q1);

        merchant(true);
        CountDownLatch ran2 = new CountDownLatch(1);
        CountDownLatch release2 = new CountDownLatch(1);
        List<Object> r2 = holdThenWait(hold(() -> edit("kc-lan", hoa, "STAFF", List.of(q1, q2), 0), ran2, release2),
                // start after Lan: Hoa is the first (and only) member republish locks, so it waits on Hoa's row,
                // which the held edit holds FOR NO KEY UPDATE, not on Lan's FOR SHARE
                ran2, release2, () -> republish.republish(new RepublishMembersCmd(MerchantId.of(m), lan,
                        UserId.of("kc-admin"))));
        assertThat(r2.get(1)).isInstanceOf(com.dotran.oms.store.application.dto.member.RepublishResultDto.class);
        assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/2");
        assertThat(versions(hoa)).as("edit then republish, in commit order").containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("remove vs rejoin through an accept: accept held → the OWNER's remove waits and removes the rejoined row; remove held on the REMOVED row → the accept waits and rejoins")
    void removeVsRejoin() throws Exception {
        for (boolean acceptFirst : new boolean[]{true, false}) {
            merchant(true);
            UUID old = insertMember(m, "kc-old", "STAFF", "REMOVED", 2);
            String code = invitations.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", List.of(),
                    UserId.of("kc-lan"))).code();
            wal.changes();
            CountDownLatch ran = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Callable<Object> acceptIt = () -> accept.accept(new AcceptInvitationCmd(code, UserId.of("kc-old")));
            Callable<Object> removeIt = () -> remove("kc-lan", old);
            List<Object> r = acceptFirst
                    ? holdThenWait(hold(acceptIt, ran, release), ran, release, removeIt)
                    : holdThenWait(hold(removeIt, ran, release), ran, release, acceptIt);
            if (acceptFirst) {
                assertThat(r.get(1)).isEqualTo(new RemovedMemberDto(old, "REMOVED", 4));
                assertThat(row(old)).isEqualTo("STAFF/REMOVED/4");
                assertThat(versions(old)).containsExactly(3L, 4L);
            } else {
                assertThat(r.get(0)).isEqualTo(new RemovedMemberDto(old, "REMOVED", 2));
                assertThat(row(old)).isEqualTo("STAFF/ACTIVE/3");
                assertThat(versions(old)).containsExactly(3L);
            }
        }
    }

    @Test
    @DisplayName("edit vs rejoin through an accept: the accept held first rejoins Kim (v3); the OWNER's edit with the version it read (2) waits on Kim, then sees the rejoined row → 409 MEMBER_CHANGED, or 200 nothing written when the body equals the rejoined state")
    void editVsRejoin() throws Exception {
        for (boolean identical : new boolean[]{false, true}) {
            merchant(true);
            UUID kim = insertMember(m, "kc-kim", "STAFF", "REMOVED", 2);
            String code = invitations.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", List.of(q1),
                    UserId.of("kc-lan"))).code();
            wal.changes();
            CountDownLatch ran = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            List<UUID> body = identical ? List.of(q1) : List.of(q1, q2);
            List<Object> r = holdThenWait(hold(() -> accept.accept(new AcceptInvitationCmd(code, UserId.of("kc-kim"))),
                    ran, release), ran, release, () -> edit("kc-lan", kim, "STAFF", body, 2));
            if (identical) {
                assertThat(r.get(1)).isInstanceOf(MemberDto.class);
                assertThat(((MemberDto) r.get(1)).version()).isEqualTo(3);
            } else {
                assertThat(code(r.get(1))).isEqualTo("MEMBER_CHANGED");
            }
            assertThat(row(kim)).isEqualTo("STAFF/ACTIVE/3");
            assertThat(stores(kim)).containsExactly(q1);
            assertThat(versions(kim)).as("only the rejoin's snapshot").containsExactly(3L);
        }
    }

    @Test
    @DisplayName("Hoa's row held past 2 s: the edit and the remove answer 503 MEMBER_BUSY, nothing written")
    void busy() throws Exception {
        merchant(true);
        CountDownLatch ran = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Object> holder = rawHold(hoa, ran, release);
        Concurrency.await(ran);
        Object e = attempt(() -> edit("kc-lan", hoa, "STAFF", List.of(q2), 0)).get(8, TimeUnit.SECONDS);
        Object r = attempt(() -> remove("kc-lan", hoa)).get(8, TimeUnit.SECONDS);
        release.countDown();
        holder.get(5, TimeUnit.SECONDS);
        assertThat(e).isInstanceOf(MemberBusyException.class);
        assertThat(r).isInstanceOf(MemberBusyException.class);
        assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/0");
        assertThat(versions(hoa)).isEmpty();
    }
}
