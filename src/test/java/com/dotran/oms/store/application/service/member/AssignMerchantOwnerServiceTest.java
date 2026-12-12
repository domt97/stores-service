package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.dto.member.OwnerAssignmentDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.event.OutboxEvent;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.OwnerConflictException;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AssignMerchantOwnerService")
class AssignMerchantOwnerServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-12T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final UserId ADMIN = UserId.of("kc-admin");
    private static final UserId LAN = UserId.of("kc-lan");
    private static final UserId TUAN = UserId.of("kc-tuan");

    @Mock private MerchantMemberRepository members;
    @Mock private OutboxEventRepository outbox;
    @Mock private OutboxEventHelper events;
    private AssignMerchantOwnerService service;

    @BeforeEach
    void setUp() {
        service = new AssignMerchantOwnerService(members, outbox, events, Clock.fixed(NOW, ZoneOffset.UTC));
        when(members.lockMerchant(M)).thenReturn(true);
        when(members.findActiveOwnerId(M)).thenReturn(Optional.empty());
        when(members.findIdByUser(any(), any())).thenReturn(Optional.empty());
        when(events.createMerchantMemberChangedOutboxEvent(any(), anyLong())).thenAnswer(inv -> mock(OutboxEvent.class));
    }

    private static MerchantMember member(UserId user, MemberRole role, MemberStatus status, long version,
                                         Set<StoreId> stores) {
        return new MerchantMember(MerchantMemberId.generateId(), M, user, role, status, version, stores, NOW, NOW, user);
    }

    private void stored(MerchantMember m) {
        when(members.findIdByUser(M, m.getUserId())).thenReturn(Optional.of(m.getId()));
        when(members.lock(m.getId(), M)).thenReturn(Optional.of(m));
        if (m.isActiveOwner()) {
            when(members.findActiveOwnerId(M)).thenReturn(Optional.of(m.getId()));
        }
    }

    private AssignOwnerCmd cmd(String user) {
        return new AssignOwnerCmd(M, user, ADMIN);
    }

    @Test
    @DisplayName("no OWNER yet, unknown user: inserted as OWNER v0 by the admin, one snapshot; lock timeout 2 s first")
    void assignNew() {
        OwnerAssignmentDto dto = service.assign(cmd("kc-tuan"));

        ArgumentCaptor<MerchantMember> inserted = ArgumentCaptor.forClass(MerchantMember.class);
        verify(members).insert(inserted.capture());
        assertThat(inserted.getValue().getUserId()).isEqualTo(TUAN);
        assertThat(inserted.getValue().getUpdatedBy()).isEqualTo(ADMIN);
        assertThat(inserted.getValue().isActiveOwner()).isTrue();
        verify(events).createMerchantMemberChangedOutboxEvent(inserted.getValue(), 0);
        verify(outbox).save(any());
        assertThat(dto.changed()).isTrue();
        assertThat(dto.version()).isZero();
        InOrder order = inOrder(members);
        order.verify(members).applyLockTimeout(Duration.ofSeconds(2));
        order.verify(members).lockMerchant(M);
    }

    @Test
    @DisplayName("transfer Lan → Tuan: old OWNER REMOVED first (v+1), then Tuan promoted (v+1); two snapshots")
    void transfer() {
        MerchantMember lan = member(LAN, MemberRole.OWNER, MemberStatus.ACTIVE, 4, Set.of());
        MerchantMember tuan = member(TUAN, MemberRole.OWNER, MemberStatus.REMOVED, 2, Set.of());
        stored(lan);
        stored(tuan);
        when(members.update(any(), eq(4L))).thenReturn(Optional.of(5L));
        when(members.update(any(), eq(2L))).thenReturn(Optional.of(3L));

        OwnerAssignmentDto dto = service.assign(cmd("kc-tuan"));

        ArgumentCaptor<MerchantMember> updated = ArgumentCaptor.forClass(MerchantMember.class);
        InOrder order = inOrder(members, events);
        order.verify(members).update(updated.capture(), eq(4L));
        order.verify(events).createMerchantMemberChangedOutboxEvent(any(), eq(5L));
        order.verify(members).update(updated.capture(), eq(2L));
        order.verify(events).createMerchantMemberChangedOutboxEvent(any(), eq(3L));
        assertThat(updated.getAllValues().get(0).getStatus()).isEqualTo(MemberStatus.REMOVED);
        assertThat(updated.getAllValues().get(0).getRole()).isEqualTo(MemberRole.OWNER);
        assertThat(updated.getAllValues().get(1).isActiveOwner()).isTrue();
        assertThat(updated.getAllValues()).allMatch(m -> m.getUpdatedBy().equals(ADMIN));
        verify(members, never()).insert(any());
        assertThat(dto.memberId()).isEqualTo(tuan.getId().getValue());
        assertThat(dto.version()).isEqualTo(3);
    }

    @Test
    @DisplayName("both rows locked in lowercase-uuid order, and every decision uses the rows as locked")
    void locksInOrderAndDecidesOnLockedRows() {
        MerchantMember lan = member(LAN, MemberRole.OWNER, MemberStatus.ACTIVE, 1, Set.of());
        MerchantMember tuan = member(TUAN, MemberRole.STAFF, MemberStatus.ACTIVE, 1, Set.of());
        stored(lan);
        stored(tuan);
        // Under the lock Tuan's row turns out to be the ACTIVE OWNER already (changed before the lock): nothing written.
        MerchantMember tuanLocked = member(TUAN, MemberRole.OWNER, MemberStatus.ACTIVE, 2, Set.of());
        when(members.lock(tuan.getId(), M)).thenReturn(Optional.of(new MerchantMember(tuan.getId(), M, TUAN,
                tuanLocked.getRole(), tuanLocked.getStatus(), 2, Set.of(), NOW, NOW, TUAN)));

        OwnerAssignmentDto dto = service.assign(cmd("kc-tuan"));

        List<MerchantMemberId> expected = MemberLocks.order(List.of(lan.getId(), tuan.getId()));
        InOrder order = inOrder(members);
        order.verify(members).lock(expected.get(0), M);
        order.verify(members).lock(expected.get(1), M);
        assertThat(dto.changed()).isFalse();
        verify(members, never()).update(any(), anyLong());
        verify(outbox, never()).save(any());
    }

    @Test
    @DisplayName("the user already is the OWNER: 200, nothing written, no event (D-A3)")
    void toCurrentOwner() {
        MerchantMember lan = member(LAN, MemberRole.OWNER, MemberStatus.ACTIVE, 7, Set.of());
        stored(lan);

        OwnerAssignmentDto dto = service.assign(cmd("kc-lan"));

        assertThat(dto.changed()).isFalse();
        assertThat(dto.version()).isEqualTo(7);
        verify(members, never()).update(any(), anyLong());
        verify(members, never()).insert(any());
        verify(outbox, never()).save(any());
    }

    @Test
    @DisplayName("promote a STAFF member: its store rows are deleted, snapshot allStores")
    void promoteStaff() {
        MerchantMember hoa = member(TUAN, MemberRole.STAFF, MemberStatus.ACTIVE, 1,
                Set.of(StoreId.of(UUID.randomUUID())));
        stored(hoa);
        when(members.update(any(), eq(1L))).thenReturn(Optional.of(2L));

        service.assign(cmd("kc-tuan"));

        verify(members).deleteStores(hoa.getId(), M);
        ArgumentCaptor<MerchantMember> written = ArgumentCaptor.forClass(MerchantMember.class);
        verify(events).createMerchantMemberChangedOutboxEvent(written.capture(), eq(2L));
        assertThat(written.getValue().allStores()).isTrue();
        assertThat(written.getValue().getStoreIds()).isEmpty();
    }

    @Test
    @DisplayName("unknown merchant → 404, nothing read or written beyond the lock")
    void unknownMerchant() {
        when(members.lockMerchant(M)).thenReturn(false);

        assertThatThrownBy(() -> service.assign(cmd("kc-tuan"))).isInstanceOf(NotFoundException.class);
        verify(members, never()).insert(any());
        verify(outbox, never()).save(any());
    }

    @Test
    @DisplayName("an invalid user id (unpaired surrogate, control char, blank) → 400 before any lock")
    void invalidUser() {
        for (String bad : new String[]{"a\uD800", "a\u0001", "", null}) {
            assertThatThrownBy(() -> service.assign(cmd(bad))).isInstanceOf(ValidationException.class)
                    .hasMessage("Invalid user id");
        }
        verify(members, never()).lockMerchant(any());
    }

    @Test
    @DisplayName("the target's row appeared meanwhile (insert 23505) → 409 OWNER_CONFLICT; no event after it")
    void uniqueViolation() {
        doThrow(new DataIntegrityViolationException("dup", new SQLException("dup", "23505"))).when(members).insert(any());

        assertThatThrownBy(() -> service.assign(cmd("kc-tuan"))).isInstanceOf(OwnerConflictException.class);
        verify(outbox, never()).save(any());
    }

    @Test
    @DisplayName("a lock timeout → 503 MEMBER_BUSY")
    void busy() {
        when(members.lockMerchant(M)).thenThrow(new UncategorizedSQLException("lock", "SELECT",
                new SQLException("lock timeout", "55P03")));

        assertThatThrownBy(() -> service.assign(cmd("kc-tuan"))).isInstanceOf(MemberBusyException.class);
    }

    @Test
    @DisplayName("one transaction of 10 s (three 2 s lock waits fit)")
    void transaction() throws Exception {
        Transactional tx = AssignMerchantOwnerService.class.getMethod("assign", AssignOwnerCmd.class)
                .getAnnotation(Transactional.class);
        assertThat(tx.timeout()).isEqualTo(10);
    }
}
