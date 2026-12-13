package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.event.OutboxEvent;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.model.MerchantMember;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.UncategorizedSQLException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Member services: list, edit, remove (stores A3)")
class MemberEditServicesTest {

    private static final Instant NOW = Instant.parse("2026-12-13T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final UserId ACTOR = UserId.of("kc-actor");
    private static final StoreId Q1 = StoreId.of(UUID.randomUUID());
    private static final StoreId Q2 = StoreId.of(UUID.randomUUID());
    private static final StoreId Q3 = StoreId.of(UUID.randomUUID());

    @Mock private MerchantMemberRepository members;
    @Mock private OutboxEventRepository outbox;
    @Mock private OutboxEventHelper events;
    private EditMemberService edit;
    private RemoveMemberService remove;
    private ListMembersService list;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        edit = new EditMemberService(members, outbox, events, clock);
        remove = new RemoveMemberService(members, outbox, events, clock);
        list = new ListMembersService(members);
        when(events.createMerchantMemberChangedOutboxEvent(any(), anyLong())).thenAnswer(i -> mock(OutboxEvent.class));
        when(members.update(any(), anyLong())).thenAnswer(i -> Optional.of((long) i.getArgument(1) + 1));
    }

    private static MerchantMember member(UserId user, MemberRole role, MemberStatus status, Set<StoreId> stores,
                                         long version) {
        return new MerchantMember(MerchantMemberId.generateId(), M, user, role, status, version, stores, NOW, NOW, user);
    }

    /** The actor: found unlocked and locked FOR SHARE as given. */
    private MerchantMember actor(MemberRole role, Set<StoreId> stores) {
        MerchantMember m = member(ACTOR, role, MemberStatus.ACTIVE, role == MemberRole.OWNER ? Set.of() : stores, 1);
        when(members.findActive(M, ACTOR)).thenReturn(Optional.of(m));
        when(members.lockShared(m.getId(), M)).thenReturn(Optional.of(m));
        return m;
    }

    /** A target: locked FOR NO KEY UPDATE as given. */
    private MerchantMember target(MemberRole role, MemberStatus status, Set<StoreId> stores, long version) {
        MerchantMember t = member(UserId.of("kc-" + UUID.randomUUID()), role, status, stores, version);
        when(members.lock(t.getId(), M)).thenReturn(Optional.of(t));
        return t;
    }

    private static EditMemberCmd cmd(MerchantMember target, String role, List<StoreId> stores, Long version) {
        return cmd(target.getId(), role, stores, version);
    }

    private static EditMemberCmd cmd(MerchantMemberId id, String role, List<StoreId> stores, Long version) {
        return new EditMemberCmd(M, id, role, stores == null ? null : stores.stream().map(StoreId::getValue).toList(),
                version, ACTOR);
    }

    private void nothingWritten() {
        verify(members, never()).update(any(), anyLong());
        verify(members, never()).deleteStores(any(), any());
        verify(members, never()).insertStores(any());
        verify(outbox, never()).save(any());
    }

    private void nothingLocked() {
        verify(members, never()).lock(any(), any());
        verify(members, never()).lockShared(any(), any());
    }

    // ---- edit: request shape (400 before any lookup) ----

    @Test
    @DisplayName("edit 400 before any lookup: role missing/unknown/OWNER; storeIds null, null entry, >1000 raw, >100 distinct; version null or < 0")
    void editShape() {
        MerchantMemberId id = MerchantMemberId.generateId();
        List<UUID> withNull = new ArrayList<>(List.of(Q1.getValue()));
        withNull.add(null);
        List<List<UUID>> badStores = List.of(withNull,
                Collections.nCopies(1001, Q1.getValue()),
                IntStream.range(0, 101).mapToObj(i -> UUID.randomUUID()).toList());
        for (String role : new String[]{null, "BOSS", "OWNER"}) {
            assertThatThrownBy(() -> edit.edit(cmd(id, role, List.of(), 1L))).isInstanceOf(ValidationException.class);
        }
        assertThatThrownBy(() -> edit.edit(cmd(id, "STAFF", null, 1L))).isInstanceOf(ValidationException.class);
        for (List<UUID> stores : badStores) {
            assertThatThrownBy(() -> edit.edit(new EditMemberCmd(M, id, "STAFF", stores, 1L, ACTOR)))
                    .isInstanceOf(ValidationException.class);
        }
        assertThatThrownBy(() -> edit.edit(cmd(id, "STAFF", List.of(), null))).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> edit.edit(cmd(id, "STAFF", List.of(), -1L))).isInstanceOf(ValidationException.class);
        verify(members, never()).findActive(any(), any());
        nothingLocked();
        nothingWritten();
    }

    // ---- edit/remove: the actor, before any lock ----

    @Test
    @DisplayName("non-member or REMOVED actor: 404 Merchant not found, nothing locked or written")
    void strangerNotFound() {
        when(members.findActive(M, ACTOR)).thenReturn(Optional.empty());
        MerchantMemberId id = MerchantMemberId.generateId();
        assertThatThrownBy(() -> edit.edit(cmd(id, "STAFF", List.of(Q1), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        assertThatThrownBy(() -> remove.remove(M, id, ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        nothingLocked();
        nothingWritten();
    }

    @Test
    @DisplayName("STAFF actor: 403 before the target is read or any row locked")
    void staffForbidden() {
        actor(MemberRole.STAFF, Set.of(Q1));
        MerchantMember t = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 1);
        assertThatThrownBy(() -> edit.edit(cmd(t, "STAFF", List.of(Q1), 1L))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> remove.remove(M, t.getId(), ACTOR)).isInstanceOf(ForbiddenException.class);
        nothingLocked();
        nothingWritten();
    }

    @Test
    @DisplayName("own membership (U1 h): 403 for the OWNER and a MANAGER, before any lock")
    void selfForbidden() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        assertThatThrownBy(() -> edit.edit(cmd(owner, "MANAGER", List.of(), 1L))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> remove.remove(M, owner.getId(), ACTOR)).isInstanceOf(ForbiddenException.class);
        MerchantMember minh = actor(MemberRole.MANAGER, Set.of(Q1));
        assertThatThrownBy(() -> edit.edit(cmd(minh, "STAFF", List.of(Q1), 1L))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> remove.remove(M, minh.getId(), ACTOR)).isInstanceOf(ForbiddenException.class);
        nothingLocked();
        nothingWritten();
    }

    // ---- under the locks ----

    @Test
    @DisplayName("locks: actor FOR SHARE and target FOR NO KEY UPDATE, one each, in lowercase-UUID order; never the merchant row")
    void lockOrder() {
        for (int i = 0; i < 10; i++) {
            MerchantMember owner = actor(MemberRole.OWNER, Set.of());
            MerchantMember t = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 1);
            when(members.countStores(eq(M), any())).thenReturn(2);
            edit.edit(cmd(t, "STAFF", List.of(Q1, Q2), 1L));
            InOrder order = inOrder(members);
            order.verify(members).applyLockTimeout(MemberTargetLocks.LOCK_TIMEOUT);
            if (MemberLocks.ORDER.compare(owner.getId(), t.getId()) < 0) {
                order.verify(members).lockShared(owner.getId(), M);
                order.verify(members).lock(t.getId(), M);
            } else {
                order.verify(members).lock(t.getId(), M);
                order.verify(members).lockShared(owner.getId(), M);
            }
            verify(members, never()).lockMerchant(any());
            verify(members, never()).lock(owner.getId(), M);
            org.mockito.Mockito.clearInvocations(members);
        }
    }

    @Test
    @DisplayName("actor changed before its lock: REMOVED → 404 Merchant not found; now STAFF → 403; nothing written")
    void actorChangedUnderLock() {
        MerchantMember minh = actor(MemberRole.MANAGER, Set.of(Q1));
        MerchantMember t = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 1);
        when(members.lockShared(minh.getId(), M)).thenReturn(Optional.of(minh.remove(ACTOR, NOW)));
        assertThatThrownBy(() -> edit.edit(cmd(t, "STAFF", List.of(Q1), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        assertThatThrownBy(() -> remove.remove(M, t.getId(), ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        when(members.lockShared(minh.getId(), M)).thenReturn(Optional.of(
                member(ACTOR, MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 2)));
        assertThatThrownBy(() -> edit.edit(cmd(t, "STAFF", List.of(Q1), 1L))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> remove.remove(M, t.getId(), ACTOR)).isInstanceOf(ForbiddenException.class);
        nothingWritten();
    }

    @Test
    @DisplayName("decided on the locked actor: a MANAGER that lost Q2 under its lock cannot see a {Q1,Q2} STAFF (404) or grant Q2 (404)")
    void decidedOnLockedActor() {
        MerchantMember minh = actor(MemberRole.MANAGER, Set.of(Q1, Q2));
        when(members.lockShared(minh.getId(), M)).thenReturn(Optional.of(
                member(ACTOR, MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1), 2)));
        MerchantMember both = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1, Q2), 1);
        MerchantMember one = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 1);
        assertThatThrownBy(() -> edit.edit(cmd(both, "STAFF", List.of(Q1), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThatThrownBy(() -> remove.remove(M, both.getId(), ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThatThrownBy(() -> edit.edit(cmd(one, "STAFF", List.of(Q1, Q2), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        nothingWritten();
    }

    @Test
    @DisplayName("target not visible → 404 Member not found (absent/other merchant, REMOVED, OWNER, another MANAGER, foreign-store or store-less STAFF); no version leaks")
    void targetNotFound() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        MerchantMemberId absent = MerchantMemberId.generateId();
        when(members.lock(absent, M)).thenReturn(Optional.empty());
        MerchantMember removedT = target(MemberRole.STAFF, MemberStatus.REMOVED, Set.of(), 4);
        assertThatThrownBy(() -> edit.edit(cmd(absent, "STAFF", List.of(), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThatThrownBy(() -> remove.remove(M, absent, ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        // Q4: editing a REMOVED member is 404 even for the OWNER, whatever the version
        assertThatThrownBy(() -> edit.edit(cmd(removedT, "STAFF", List.of(), 0L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");

        MerchantMember minh = actor(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember ownerT = target(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of(), 3);
        MerchantMember thao = target(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1), 3);
        MerchantMember foreign = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1, Q3), 3);
        MerchantMember none = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(), 3);
        for (MerchantMember t : List.of(ownerT, thao, foreign, none, removedT)) {
            assertThatThrownBy(() -> edit.edit(cmd(t, "STAFF", List.of(Q1), 0L)))
                    .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
            assertThatThrownBy(() -> remove.remove(M, t.getId(), ACTOR))
                    .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        }
        nothingWritten();
        assertThat(owner).isNotNull();
        assertThat(minh).isNotNull();
    }

    @Test
    @DisplayName("MANAGER grants: role MANAGER 403, no store 403 (U11), a store it lacks 404 Store not found; nothing written")
    void managerGrants() {
        actor(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 1);
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "MANAGER", List.of(Q1), 1L))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "STAFF", List.of(), 1L))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "STAFF", List.of(Q1, Q3), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        nothingWritten();
    }

    @Test
    @DisplayName("OWNER grants a store not of the merchant: 404 Store not found; an empty set skips the store count")
    void ownerUnknownStore() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 1);
        when(members.countStores(eq(M), any())).thenReturn(1);
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "STAFF", List.of(Q1, Q3), 1L)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        nothingWritten();

        edit.edit(cmd(hoa, "STAFF", List.of(), 1L));
        verify(members, never()).countStores(eq(M), eq(Set.of()));
    }

    @Test
    @DisplayName("same role and stores: 200 with the current version, nothing written — even with a stale version (a retry)")
    void noOp() {
        actor(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1, Q2), 7);
        MemberDto dto = edit.edit(cmd(hoa, "STAFF", List.of(Q2, Q1, Q2), 6L));
        assertThat(dto.version()).isEqualTo(7);
        assertThat(dto.storeIds()).containsExactlyInAnyOrder(Q1.getValue(), Q2.getValue());
        nothingWritten();
    }

    @Test
    @DisplayName("a different edit with a stale version: 409 MEMBER_CHANGED, nothing written")
    void stale() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 5);
        when(members.countStores(eq(M), any())).thenReturn(2);
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "STAFF", List.of(Q1, Q2), 4L)))
                .isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("MEMBER_CHANGED"))
                .hasMessageNotContaining("5");
        nothingWritten();
    }

    @Test
    @DisplayName("OWNER edits STAFF to MANAGER of {Q1,Q2}: guarded update on the locked version, stores replaced, one snapshot v+1")
    void ownerEdits() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 5);
        when(members.countStores(eq(M), any())).thenReturn(2);

        MemberDto dto = edit.edit(cmd(hoa, "MANAGER", List.of(Q1, Q2), 5L));

        ArgumentCaptor<MerchantMember> written = ArgumentCaptor.forClass(MerchantMember.class);
        InOrder order = inOrder(members, outbox);
        order.verify(members).update(written.capture(), eq(5L));
        order.verify(members).deleteStores(hoa.getId(), M);
        order.verify(members).insertStores(written.getValue());
        order.verify(outbox).save(any());
        assertThat(written.getValue().getRole()).isEqualTo(MemberRole.MANAGER);
        assertThat(written.getValue().getUpdatedBy()).isEqualTo(ACTOR);
        ArgumentCaptor<MerchantMember> snapshot = ArgumentCaptor.forClass(MerchantMember.class);
        verify(events).createMerchantMemberChangedOutboxEvent(snapshot.capture(), eq(6L));
        assertThat(snapshot.getValue().getVersion()).isEqualTo(6);
        assertThat(snapshot.getValue().getStoreIds()).containsExactlyInAnyOrder(Q1, Q2);
        assertThat(dto).isEqualTo(new MemberDto(hoa.getId().getValue(), hoa.getUserId().getValue(), "MANAGER",
                snapshot.getValue().snapshotStoreIds().stream().map(StoreId::getValue).toList(), "ACTIVE", 6));
    }

    @Test
    @DisplayName("OWNER demotes a MANAGER to STAFF with no stores; a MANAGER moves its STAFF between its own stores (Q3)")
    void demoteAndMove() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember minh = target(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1, Q2), 2);
        assertThat(edit.edit(cmd(minh, "STAFF", List.of(), 2L)).storeIds()).isEmpty();
        verify(members, never()).countStores(any(), any());

        actor(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 3);
        assertThat(edit.edit(cmd(hoa, "STAFF", List.of(Q2), 3L)).storeIds()).containsExactly(Q2.getValue());
    }

    @Test
    @DisplayName("guard miss under the row lock is an assertion (500), nothing published")
    void guardMiss() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 5);
        when(members.update(any(), anyLong())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "STAFF", List.of(), 5L))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> remove.remove(M, hoa.getId(), ACTOR)).isInstanceOf(IllegalStateException.class);
        verify(outbox, never()).save(any());
    }

    @Test
    @DisplayName("lock wait over 2 s (55P03): 503 MEMBER_BUSY, nothing written")
    void busy() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 5);
        UncategorizedSQLException timeout = new UncategorizedSQLException("lock", "SELECT",
                new SQLException("lock timeout", "55P03"));
        when(members.lock(hoa.getId(), M)).thenThrow(timeout);
        when(members.lockShared(owner.getId(), M)).thenThrow(timeout);
        assertThatThrownBy(() -> edit.edit(cmd(hoa, "STAFF", List.of(), 5L))).isInstanceOf(MemberBusyException.class);
        assertThatThrownBy(() -> remove.remove(M, hoa.getId(), ACTOR)).isInstanceOf(MemberBusyException.class);
        nothingWritten();
    }

    // ---- remove ----

    @Test
    @DisplayName("remove: REMOVED, last role kept, stores deleted in the same transaction, one snapshot v+1, never insertStores")
    void removes() {
        actor(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember hoa = target(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1), 3);

        RemovedMemberDto dto = remove.remove(M, hoa.getId(), ACTOR);

        ArgumentCaptor<MerchantMember> written = ArgumentCaptor.forClass(MerchantMember.class);
        InOrder order = inOrder(members, outbox);
        order.verify(members).update(written.capture(), eq(3L));
        order.verify(members).deleteStores(hoa.getId(), M);
        order.verify(outbox).save(any());
        verify(members, never()).insertStores(any());
        assertThat(written.getValue().getStatus()).isEqualTo(MemberStatus.REMOVED);
        ArgumentCaptor<MerchantMember> snapshot = ArgumentCaptor.forClass(MerchantMember.class);
        verify(events).createMerchantMemberChangedOutboxEvent(snapshot.capture(), eq(4L));
        assertThat(snapshot.getValue().getRole()).isEqualTo(MemberRole.STAFF);
        assertThat(snapshot.getValue().getStatus()).isEqualTo(MemberStatus.REMOVED);
        assertThat(snapshot.getValue().getStoreIds()).isEmpty();
        assertThat(snapshot.getValue().allStores()).isFalse();
        assertThat(dto).isEqualTo(new RemovedMemberDto(hoa.getId().getValue(), "REMOVED", 4));
    }

    @Test
    @DisplayName("remove repeated (Q5): OWNER 200 with the current version, nothing written; MANAGER 404")
    void removeRepeated() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember gone = target(MemberRole.STAFF, MemberStatus.REMOVED, Set.of(), 4);
        assertThat(remove.remove(M, gone.getId(), ACTOR)).isEqualTo(new RemovedMemberDto(gone.getId().getValue(),
                "REMOVED", 4));
        nothingWritten();

        actor(MemberRole.MANAGER, Set.of(Q1));
        assertThatThrownBy(() -> remove.remove(M, gone.getId(), ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        nothingWritten();
    }

    @Test
    @DisplayName("OWNER removes a MANAGER: allowed")
    void ownerRemovesManager() {
        actor(MemberRole.OWNER, Set.of());
        MerchantMember minh = target(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1), 2);
        assertThat(remove.remove(M, minh.getId(), ACTOR).status()).isEqualTo("REMOVED");
        verify(members).deleteStores(minh.getId(), M);
    }

    // ---- list ----

    @Test
    @DisplayName("list: OWNER and MANAGER read their page (size+1, nextAfter), STAFF 403, stranger 404; no locks")
    void listMembers() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        MerchantMember a = member(UserId.of("kc-a"), MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q2, Q1), 1);
        MerchantMember b = member(UserId.of("kc-b"), MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(), 1);
        when(members.pageMembers(owner, null, 2)).thenReturn(List.of(a, b));
        PageDto<MemberDto> page = list.list(M, ACTOR, null, 1);
        assertThat(page.items()).singleElement().satisfies(i -> {
            assertThat(i.memberId()).isEqualTo(a.getId().getValue());
            assertThat(i.userId()).isEqualTo("kc-a");
            assertThat(i.storeIds()).isEqualTo(a.snapshotStoreIds().stream().map(StoreId::getValue).toList());
            assertThat(i.status()).isEqualTo("ACTIVE");
        });
        assertThat(page.nextAfter()).isEqualTo(a.getId().getValue());

        MerchantMember minh = actor(MemberRole.MANAGER, Set.of(Q1));
        when(members.pageMembers(minh, a.getId().getValue(), 21)).thenReturn(List.of(b));
        assertThat(list.list(M, ACTOR, a.getId().getValue(), 20).nextAfter()).isNull();

        actor(MemberRole.STAFF, Set.of(Q1));
        assertThatThrownBy(() -> list.list(M, ACTOR, null, 20)).isInstanceOf(ForbiddenException.class);
        when(members.findActive(M, ACTOR)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> list.list(M, ACTOR, null, 20))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        verify(members, org.mockito.Mockito.times(2)).pageMembers(any(), any(), anyInt());
        nothingLocked();
    }
}
