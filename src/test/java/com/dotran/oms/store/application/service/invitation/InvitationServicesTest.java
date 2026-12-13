package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.CreatedInvitationDto;
import com.dotran.oms.store.application.dto.invitation.InvitationDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.model.MerchantInvitation;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.store.domain.valueobject.InvitationCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Invitation services: create, list, revoke")
class InvitationServicesTest {

    private static final Instant NOW = Instant.parse("2026-12-13T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final UserId ACTOR = UserId.of("kc-actor");
    private static final StoreId Q1 = StoreId.of(UUID.randomUUID());
    private static final StoreId Q2 = StoreId.of(UUID.randomUUID());

    @Mock private MerchantMemberRepository members;
    @Mock private MerchantInvitationRepository invitations;
    @Mock private InvitationCodeGenerator codes;
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private CreateInvitationService create;
    private ListInvitationsService list;
    private RevokeInvitationService revoke;

    @BeforeEach
    void setUp() {
        create = new CreateInvitationService(members, invitations, codes, clock);
        list = new ListInvitationsService(members, invitations, clock);
        revoke = new RevokeInvitationService(members, invitations, clock);
        when(codes.next()).thenReturn(InvitationCode.fromBytes(new byte[32]));
    }

    private MerchantMember actor(MemberRole role, Set<StoreId> stores) {
        MerchantMember m = new MerchantMember(MerchantMemberId.generateId(), M, ACTOR, role, MemberStatus.ACTIVE, 1,
                role == MemberRole.OWNER ? Set.of() : stores, NOW, NOW, ACTOR);
        when(members.findActive(M, ACTOR)).thenReturn(Optional.of(m));
        when(members.lockShared(m.getId(), M)).thenReturn(Optional.of(m));
        return m;
    }

    private static CreateInvitationCmd cmd(String role, List<UUID> stores) {
        return new CreateInvitationCmd(M, role, stores, ACTOR);
    }

    private void neverWritten() {
        verify(invitations, never()).insert(any(), any());
    }

    // ---- create ----

    @Test
    @DisplayName("OWNER invites a MANAGER for two stores (duplicates dropped): one insert, the hash stored, the code returned")
    void ownerCreates() {
        actor(MemberRole.OWNER, Set.of());
        when(members.countStores(eq(M), any())).thenReturn(2);

        CreatedInvitationDto dto = create.create(cmd("MANAGER", List.of(Q1.getValue(), Q2.getValue(), Q1.getValue())));

        ArgumentCaptor<MerchantInvitation> saved = ArgumentCaptor.forClass(MerchantInvitation.class);
        ArgumentCaptor<byte[]> hash = ArgumentCaptor.forClass(byte[].class);
        verify(invitations).insert(saved.capture(), hash.capture());
        assertThat(saved.getValue().getStoreIds()).containsExactlyInAnyOrder(Q1, Q2);
        assertThat(saved.getValue().getRole()).isEqualTo(MemberRole.MANAGER);
        assertThat(hash.getValue()).isEqualTo(InvitationCode.fromBytes(new byte[32]).hash());
        assertThat(dto.code()).isEqualTo(InvitationCode.fromBytes(new byte[32]).reveal());
        assertThat(dto.toString()).doesNotContain(dto.code());
    }

    @Test
    @DisplayName("OWNER with no stores: allowed (U11), no store count query")
    void ownerNoStores() {
        actor(MemberRole.OWNER, Set.of());
        create.create(cmd("STAFF", List.of()));
        verify(invitations).insert(any(), any());
        verify(members, never()).countStores(any(), any());
    }

    @Test
    @DisplayName("OWNER naming a store of another merchant or an unknown one: 404 Store not found, nothing written")
    void ownerUnknownStore() {
        actor(MemberRole.OWNER, Set.of());
        when(members.countStores(eq(M), any())).thenReturn(1);
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of(Q1.getValue(), Q2.getValue()))))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        neverWritten();
    }

    @Test
    @DisplayName("MANAGER: STAFF for held stores ok; MANAGER role 403; no stores 403; a store not held 404")
    void manager() {
        actor(MemberRole.MANAGER, Set.of(Q1));
        create.create(cmd("STAFF", List.of(Q1.getValue())));
        verify(invitations).insert(any(), any());

        assertThatThrownBy(() -> create.create(cmd("MANAGER", List.of(Q1.getValue()))))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of()))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of(Q1.getValue(), Q2.getValue()))))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        verify(members, never()).countStores(any(), any());
    }

    @Test
    @DisplayName("STAFF 403; non-member or REMOVED 404 Merchant not found; nothing written")
    void staffAndStrangers() {
        actor(MemberRole.STAFF, Set.of(Q1));
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of(Q1.getValue()))))
                .isInstanceOf(ForbiddenException.class);
        when(members.findActive(M, ACTOR)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of(Q1.getValue()))))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        neverWritten();
    }

    @Test
    @DisplayName("the request shape is checked first (400, before any lookup): role OWNER/unknown/missing, storeIds missing/null/over 100")
    void shape() {
        List<UUID> many = IntStream.range(0, 101).mapToObj(i -> UUID.randomUUID()).toList();
        List<UUID> withNull = new ArrayList<>(Arrays.asList(Q1.getValue(), null));
        for (CreateInvitationCmd bad : List.of(cmd("OWNER", List.of()), cmd("ADMIN", List.of()), cmd(null, List.of()),
                cmd("STAFF", null), cmd("STAFF", withNull), cmd("STAFF", many),
                cmd("STAFF", Collections.nCopies(1001, Q1.getValue())))) {
            assertThatThrownBy(() -> create.create(bad)).isInstanceOf(ValidationException.class);
        }
        verify(members, never()).findActive(any(), any());
        neverWritten();
    }

    @Test
    @DisplayName("the actor's role changed before its lock: decided on the locked row (MANAGER → STAFF: 403)")
    void decidesOnLockedRow() {
        MerchantMember asRead = actor(MemberRole.MANAGER, Set.of(Q1));
        MerchantMember locked = new MerchantMember(asRead.getId(), M, ACTOR, MemberRole.STAFF, MemberStatus.ACTIVE, 2,
                Set.of(Q1), NOW, NOW, ACTOR);
        when(members.lockShared(asRead.getId(), M)).thenReturn(Optional.of(locked));
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of(Q1.getValue())))).isInstanceOf(ForbiddenException.class);
        neverWritten();
    }

    @Test
    @DisplayName("a lock wait that runs out → 503 MEMBER_BUSY")
    void busy() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        when(members.lockShared(owner.getId(), M)).thenThrow(new UncategorizedSQLException("lock", "SELECT",
                new SQLException("lock timeout", "55P03")));
        assertThatThrownBy(() -> create.create(cmd("STAFF", List.of()))).isInstanceOf(MemberBusyException.class);
    }

    // ---- list ----

    @Test
    @DisplayName("list: OWNER all, MANAGER its query, STAFF 403, stranger 404; stores filled; EXPIRED derived")
    void listing() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        MerchantInvitation expired = new MerchantInvitation(UUID.randomUUID(), M, MemberRole.STAFF, Set.of(),
                InvitationStatus.PENDING, NOW.minusSeconds(1), owner.getId(), null, null, NOW.minusSeconds(999),
                NOW.minusSeconds(999));
        when(invitations.pageForOwner(M, null, 21)).thenReturn(List.of(expired));
        when(invitations.storesOf(eq(M), any())).thenReturn(Map.of(expired.getId(), Set.of(Q1)));

        PageDto<InvitationDto> page = list.list(M, ACTOR, null, 20);
        assertThat(page.items()).singleElement().satisfies(i -> {
            assertThat(i.status()).isEqualTo("EXPIRED");
            assertThat(i.storeIds()).containsExactly(Q1.getValue());
        });
        assertThat(page.nextAfter()).isNull();

        MerchantMember manager = actor(MemberRole.MANAGER, Set.of(Q1));
        when(invitations.pageForManager(M, manager.getId(), null, 21)).thenReturn(List.of());
        assertThat(list.list(M, ACTOR, null, 20).items()).isEmpty();
        verify(invitations).pageForManager(M, manager.getId(), null, 21);

        actor(MemberRole.STAFF, Set.of(Q1));
        assertThatThrownBy(() -> list.list(M, ACTOR, null, 20)).isInstanceOf(ForbiddenException.class);
        when(members.findActive(M, ACTOR)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> list.list(M, ACTOR, null, 20)).isInstanceOf(MemberAccessNotFoundException.class);
    }

    // ---- revoke ----

    private MerchantInvitation stored(InvitationStatus status, MemberRole role, Set<StoreId> stores) {
        MerchantInvitation i = new MerchantInvitation(UUID.randomUUID(), M, role, stores, status, NOW.plusSeconds(60),
                MerchantMemberId.generateId(), status == InvitationStatus.ACCEPTED ? "kc-hoa" : null,
                status == InvitationStatus.REVOKED ? MerchantMemberId.generateId() : null, NOW, NOW);
        when(invitations.lockById(i.getId(), M)).thenReturn(Optional.of(i));
        return i;
    }

    @Test
    @DisplayName("revoke: PENDING → REVOKED by the actor; REVOKED → nothing written; ACCEPTED → 409 INVITATION_USED")
    void revoking() {
        MerchantMember owner = actor(MemberRole.OWNER, Set.of());
        MerchantInvitation pending = stored(InvitationStatus.PENDING, MemberRole.STAFF, Set.of(Q1));
        when(invitations.revoke(pending.getId(), M, owner.getId(), NOW)).thenReturn(true);
        assertThat(revoke.revoke(M, pending.getId(), ACTOR)).isEqualTo("REVOKED");
        verify(invitations).revoke(pending.getId(), M, owner.getId(), NOW);

        MerchantInvitation revoked = stored(InvitationStatus.REVOKED, MemberRole.STAFF, Set.of(Q1));
        assertThat(revoke.revoke(M, revoked.getId(), ACTOR)).isEqualTo("REVOKED");
        verify(invitations, never()).revoke(eq(revoked.getId()), any(), any(), any());

        MerchantInvitation accepted = stored(InvitationStatus.ACCEPTED, MemberRole.STAFF, Set.of(Q1));
        assertThatThrownBy(() -> revoke.revoke(M, accepted.getId(), ACTOR))
                .isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("INVITATION_USED"));
    }

    @Test
    @DisplayName("revoke: STAFF 403 and a stranger 404 before any invitation is read or locked")
    void revokeNoOracle() {
        UUID id = UUID.randomUUID();
        actor(MemberRole.STAFF, Set.of(Q1));
        assertThatThrownBy(() -> revoke.revoke(M, id, ACTOR)).isInstanceOf(ForbiddenException.class);
        when(members.findActive(M, ACTOR)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> revoke.revoke(M, id, ACTOR)).isInstanceOf(MemberAccessNotFoundException.class)
                .hasMessage("Merchant not found");
        verify(invitations, never()).lockById(any(), any());
    }

    @Test
    @DisplayName("revoke by a MANAGER: one it could create → REVOKED; otherwise the same 404 as an unknown id")
    void managerRevoke() {
        MerchantMember manager = actor(MemberRole.MANAGER, Set.of(Q1));
        MerchantInvitation mine = stored(InvitationStatus.PENDING, MemberRole.STAFF, Set.of(Q1));
        when(invitations.revoke(any(), any(), any(), any())).thenReturn(true);
        assertThat(revoke.revoke(M, mine.getId(), ACTOR)).isEqualTo("REVOKED");

        MerchantInvitation notMine = stored(InvitationStatus.PENDING, MemberRole.STAFF, Set.of(Q1, Q2));
        assertThatThrownBy(() -> revoke.revoke(M, notMine.getId(), ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Invitation not found");
        when(invitations.lockById(any(), eq(M))).thenReturn(Optional.empty());
        assertThatThrownBy(() -> revoke.revoke(M, UUID.randomUUID(), ACTOR))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Invitation not found");
        verify(invitations, never()).revoke(eq(notMine.getId()), any(), any(), any());
        assertThat(manager.getRole()).isEqualTo(MemberRole.MANAGER);
    }
}
