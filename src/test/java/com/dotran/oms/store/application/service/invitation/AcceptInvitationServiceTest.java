package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.support.PgErrors;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.event.OutboxEvent;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.model.MerchantInvitation;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.store.domain.valueobject.InvitationCode;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AcceptInvitationService")
class AcceptInvitationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-13T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final UserId HOA = UserId.of("kc-hoa");
    private static final StoreId Q1 = StoreId.of(UUID.randomUUID());
    /** The shared vector of InvitationCodeTest: 32 zero bytes. */
    private static final String CODE = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Mock private MerchantInvitationRepository invitations;
    @Mock private MerchantMemberRepository members;
    @Mock private OutboxEventRepository outbox;
    @Mock private OutboxEventHelper events;
    private AcceptInvitationService service;
    private MerchantMember creator;

    @BeforeEach
    void setUp() {
        service = new AcceptInvitationService(invitations, members, outbox, events, Clock.fixed(NOW, ZoneOffset.UTC));
        creator = member(UserId.of("kc-minh"), MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1));
        when(members.lockShared(creator.getId(), M)).thenReturn(Optional.of(creator));
        when(members.findIdByUser(M, HOA)).thenReturn(Optional.empty());
        when(invitations.accept(any(), any(), any(), any())).thenReturn(true);
        when(events.createMerchantMemberChangedOutboxEvent(any(), anyLong())).thenAnswer(i -> mock(OutboxEvent.class));
    }

    private static MerchantMember member(UserId user, MemberRole role, MemberStatus status, Set<StoreId> stores) {
        return new MerchantMember(MerchantMemberId.generateId(), M, user, role, status, 4,
                status == MemberStatus.ACTIVE && role != MemberRole.OWNER ? stores : Set.of(), NOW, NOW, user);
    }

    private MerchantInvitation stored(InvitationStatus status, Instant expiresAt, MerchantMemberId by) {
        MerchantInvitation i = new MerchantInvitation(UUID.randomUUID(), M, MemberRole.STAFF, Set.of(Q1), status,
                expiresAt, by, status == InvitationStatus.ACCEPTED ? "kc-x" : null,
                status == InvitationStatus.REVOKED ? by : null, NOW.minusSeconds(60), NOW.minusSeconds(60));
        when(invitations.lockByCodeHash(any())).thenReturn(Optional.of(i));
        return i;
    }

    private AcceptedInvitationDto accept() {
        return service.accept(new AcceptInvitationCmd(CODE, HOA));
    }

    private void nothingWritten() {
        verify(members, never()).insert(any());
        verify(members, never()).update(any(), anyLong());
        verify(members, never()).insertStores(any());
        verify(outbox, never()).save(any());
        verify(invitations, never()).accept(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a new member: insert v0, its stores, one snapshot v0, the invitation ACCEPTED; invitation locked first")
    void newMember() {
        MerchantInvitation inv = stored(InvitationStatus.PENDING, NOW.plusSeconds(60), creator.getId());

        AcceptedInvitationDto dto = accept();

        ArgumentCaptor<MerchantMember> inserted = ArgumentCaptor.forClass(MerchantMember.class);
        InOrder order = inOrder(invitations, members, outbox);
        order.verify(invitations).lockByCodeHash(InvitationCode.parse(CODE).hash());
        order.verify(members).lockShared(creator.getId(), M);
        order.verify(members).insert(inserted.capture());
        order.verify(members).insertStores(inserted.getValue());
        order.verify(outbox).save(any());
        order.verify(invitations).accept(inv.getId(), M, "kc-hoa", NOW);
        assertThat(inserted.getValue().getRole()).isEqualTo(MemberRole.STAFF);
        assertThat(inserted.getValue().getStoreIds()).containsExactly(Q1);
        verify(events).createMerchantMemberChangedOutboxEvent(inserted.getValue(), 0);
        assertThat(dto.storeIds()).containsExactly(Q1.getValue());
    }

    @Test
    @DisplayName("a REMOVED ex-OWNER rejoins as STAFF: same id, update v+1 under its row lock, stores replaced, snapshot v+1")
    void rejoin() {
        stored(InvitationStatus.PENDING, NOW.plusSeconds(60), creator.getId());
        MerchantMember exOwner = member(HOA, MemberRole.OWNER, MemberStatus.REMOVED, Set.of());
        when(members.findIdByUser(M, HOA)).thenReturn(Optional.of(exOwner.getId()));
        when(members.lock(exOwner.getId(), M)).thenReturn(Optional.of(exOwner));
        when(members.update(any(), eq(4L))).thenReturn(Optional.of(5L));

        AcceptedInvitationDto dto = accept();

        assertThat(dto.memberId()).isEqualTo(exOwner.getId().getValue());
        assertThat(dto.role()).isEqualTo("STAFF");
        verify(members, never()).insert(any());
        verify(members).deleteStores(exOwner.getId(), M);
        ArgumentCaptor<MerchantMember> snapshot = ArgumentCaptor.forClass(MerchantMember.class);
        verify(events).createMerchantMemberChangedOutboxEvent(snapshot.capture(), eq(5L));
        assertThat(snapshot.getValue().getVersion()).isEqualTo(5);
        assertThat(snapshot.getValue().getStoreIds()).containsExactly(Q1);
    }

    @Test
    @DisplayName("refusals write nothing: unknown/revoked/expired 404; accepted 409 USED; creator invalid 409; already member 409")
    void refusals() {
        when(invitations.lockByCodeHash(any())).thenReturn(Optional.empty());
        assertThatThrownBy(this::accept).isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Invitation not found");

        stored(InvitationStatus.REVOKED, NOW.plusSeconds(60), creator.getId());
        assertThatThrownBy(this::accept).isInstanceOf(MemberAccessNotFoundException.class);
        stored(InvitationStatus.PENDING, NOW, creator.getId());
        assertThatThrownBy(this::accept).as("expired").isInstanceOf(MemberAccessNotFoundException.class);
        stored(InvitationStatus.ACCEPTED, NOW.minusSeconds(1), creator.getId());
        assertThatThrownBy(this::accept).as("accepted, even when also expired").isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("INVITATION_USED"));

        // U12: the creator lost Q1
        stored(InvitationStatus.PENDING, NOW.plusSeconds(60), creator.getId());
        MerchantMember shrunk = new MerchantMember(creator.getId(), M, creator.getUserId(), MemberRole.MANAGER,
                MemberStatus.ACTIVE, 5, Set.of(StoreId.of(UUID.randomUUID())), NOW, NOW, creator.getUserId());
        when(members.lockShared(creator.getId(), M)).thenReturn(Optional.of(shrunk));
        assertThatThrownBy(this::accept).isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("INVITATION_INVALID"));
        when(members.lockShared(creator.getId(), M)).thenReturn(Optional.of(creator));

        MerchantMember active = member(HOA, MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1));
        when(members.findIdByUser(M, HOA)).thenReturn(Optional.of(active.getId()));
        when(members.lock(active.getId(), M)).thenReturn(Optional.of(active));
        assertThatThrownBy(this::accept).isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("ALREADY_MEMBER"));
        nothingWritten();
    }

    @Test
    @DisplayName("the creator accepting its own invitation: one row, locked once FOR NO KEY UPDATE → ALREADY_MEMBER")
    void creatorAcceptsOwn() {
        MerchantMember owner = member(HOA, MemberRole.OWNER, MemberStatus.ACTIVE, Set.of());
        stored(InvitationStatus.PENDING, NOW.plusSeconds(60), owner.getId());
        when(members.findIdByUser(M, HOA)).thenReturn(Optional.of(owner.getId()));
        when(members.lock(owner.getId(), M)).thenReturn(Optional.of(owner));

        assertThatThrownBy(this::accept).isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("ALREADY_MEMBER"));
        verify(members, times(1)).lock(owner.getId(), M);
        verify(members, never()).lockShared(eq(owner.getId()), any());
        nothingWritten();
    }

    @Test
    @DisplayName("a 23505 on the member key → ALREADY_MEMBER; on any other constraint it is not hidden")
    void uniqueViolations() {
        stored(InvitationStatus.PENDING, NOW.plusSeconds(60), creator.getId());
        doThrow(new DataIntegrityViolationException("dup", PgErrors.uniqueViolation("uk_merchant_members_merchant_user")))
                .when(members).insert(any());
        assertThatThrownBy(this::accept).isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("ALREADY_MEMBER"));

        doThrow(new DataIntegrityViolationException("dup", PgErrors.uniqueViolation("pk_merchant_member_stores")))
                .when(members).insert(any());
        assertThatThrownBy(this::accept).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("shape first: a malformed code or a sub with an unpaired surrogate → 400 before any lookup")
    void shape() {
        assertThatThrownBy(() -> service.accept(new AcceptInvitationCmd("short", HOA))).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.accept(new AcceptInvitationCmd(CODE, UserId.of("kc\uD800"))))
                .isInstanceOf(ValidationException.class);
        verify(invitations, never()).lockByCodeHash(any());
        assertThat(new AcceptInvitationCmd(CODE, HOA).toString()).doesNotContain(CODE);
    }

    @Test
    @DisplayName("guard misses under the row locks are assertions (500)")
    void guardMisses() {
        stored(InvitationStatus.PENDING, NOW.plusSeconds(60), creator.getId());
        when(invitations.accept(any(), any(), any(), any())).thenReturn(false);
        assertThatThrownBy(this::accept).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("one transaction of 10 s")
    void transaction() throws Exception {
        assertThat(AcceptInvitationService.class.getMethod("accept", AcceptInvitationCmd.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(10);
    }
}
