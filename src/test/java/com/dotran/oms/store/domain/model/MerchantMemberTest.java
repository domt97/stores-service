package com.dotran.oms.store.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("MerchantMember")
class MerchantMemberTest {

    private static final Instant T0 = Instant.parse("2026-12-12T09:00:00Z");
    private static final Instant T1 = T0.plusSeconds(60);
    private static final UserId LAN = UserId.of("kc-lan");
    private static final UserId ADMIN = UserId.of("kc-admin");
    private static final StoreId Q2 = StoreId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final StoreId Q1 = StoreId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b1"));

    private static MerchantMember staff(Set<StoreId> stores) {
        return new MerchantMember(MerchantMemberId.generateId(), MerchantId.newMerchantId(), UserId.of("kc-hoa"),
                MemberRole.STAFF, MemberStatus.ACTIVE, 3, stores, T0, T0, LAN);
    }

    @Test
    @DisplayName("a new OWNER: version 0, ACTIVE, all stores (snapshot allStores true, no store list), by the registrant")
    void newOwner() {
        MerchantMember owner = MerchantMember.newOwner(MerchantId.newMerchantId(), LAN, LAN, T0);

        assertThat(owner.getVersion()).isZero();
        assertThat(owner.isActiveOwner()).isTrue();
        assertThat(owner.allStores()).isTrue();
        assertThat(owner.snapshotStoreIds()).isEmpty();
        assertThat(owner.getUpdatedBy()).isEqualTo(LAN);
    }

    @Test
    @DisplayName("remove: REMOVED, role kept, no stores, not allStores, by whom and when")
    void remove() {
        MerchantMember owner = MerchantMember.newOwner(MerchantId.newMerchantId(), LAN, LAN, T0);
        MerchantMember removed = owner.remove(ADMIN, T1);

        assertThat(removed.getStatus()).isEqualTo(MemberStatus.REMOVED);
        assertThat(removed.getRole()).isEqualTo(MemberRole.OWNER);
        assertThat(removed.allStores()).isFalse();
        assertThat(removed.snapshotStoreIds()).isEmpty();
        assertThat(removed.getUpdatedBy()).isEqualTo(ADMIN);
        assertThat(removed.getUpdatedAt()).isEqualTo(T1);
        assertThat(removed.getId()).isEqualTo(owner.getId());
        assertThat(removed.getVersion()).isEqualTo(owner.getVersion()); // only the database moves the version
    }

    @Test
    @DisplayName("promote a STAFF member (or a removed member) to OWNER: ACTIVE, its stores dropped")
    void promote() {
        MerchantMember promoted = staff(Set.of(Q1, Q2)).promoteToOwner(ADMIN, T1);
        assertThat(promoted.isActiveOwner()).isTrue();
        assertThat(promoted.getStoreIds()).isEmpty();
        assertThat(promoted.allStores()).isTrue();

        MerchantMember back = MerchantMember.newOwner(MerchantId.newMerchantId(), LAN, LAN, T0).remove(ADMIN, T0)
                .promoteToOwner(ADMIN, T1);
        assertThat(back.isActiveOwner()).isTrue();
    }

    @Test
    @DisplayName("an ACTIVE STAFF snapshot lists its stores sorted by id string; allStores false")
    void staffSnapshot() {
        MerchantMember staff = staff(Set.of(Q2, Q1));
        assertThat(staff.allStores()).isFalse();
        assertThat(staff.snapshotStoreIds()).containsExactly(Q1, Q2);
    }

    @Test
    @DisplayName("newMember: ACTIVE MANAGER/STAFF v0 with the invitation's stores; never an OWNER")
    void newMember() {
        MerchantMember hoa = MerchantMember.newMember(MerchantId.newMerchantId(), UserId.of("kc-hoa"), MemberRole.STAFF,
                Set.of(Q1), UserId.of("kc-hoa"), T0);
        assertThat(hoa.isActive()).isTrue();
        assertThat(hoa.getVersion()).isZero();
        assertThat(hoa.getStoreIds()).containsExactly(Q1);
        assertThat(hoa.allStores()).isFalse();
        assertThatThrownBy(() -> MerchantMember.newMember(MerchantId.newMerchantId(), LAN, MemberRole.OWNER, Set.of(),
                LAN, T0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("rejoin: only from REMOVED; same id and createdAt; an ex-OWNER may return as MANAGER; never as OWNER")
    void rejoin() {
        MerchantMember exOwner = MerchantMember.newOwner(MerchantId.newMerchantId(), LAN, LAN, T0).remove(ADMIN, T0);
        MerchantMember back = exOwner.rejoin(MemberRole.MANAGER, Set.of(Q1, Q2), LAN, T1);
        assertThat(back.getId()).isEqualTo(exOwner.getId());
        assertThat(back.getCreatedAt()).isEqualTo(T0);
        assertThat(back.getRole()).isEqualTo(MemberRole.MANAGER);
        assertThat(back.isActive()).isTrue();
        assertThat(back.getStoreIds()).containsExactlyInAnyOrder(Q1, Q2);
        assertThat(back.getUpdatedBy()).isEqualTo(LAN);
        assertThatThrownBy(() -> exOwner.rejoin(MemberRole.OWNER, Set.of(), LAN, T1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> back.rejoin(MemberRole.STAFF, Set.of(), LAN, T1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("invariants: at most 100 stores; only an ACTIVE MANAGER/STAFF holds stores; version >= 0")
    void invariants() {
        Set<StoreId> many = IntStream.range(0, 101).mapToObj(i -> StoreId.of(UUID.randomUUID())).collect(Collectors.toSet());
        assertThatThrownBy(() -> staff(many)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MerchantMember(MerchantMemberId.generateId(), MerchantId.newMerchantId(), LAN,
                MemberRole.OWNER, MemberStatus.ACTIVE, 0, Set.of(Q1), T0, T0, LAN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MerchantMember(MerchantMemberId.generateId(), MerchantId.newMerchantId(), LAN,
                MemberRole.STAFF, MemberStatus.REMOVED, 0, Set.of(Q1), T0, T0, LAN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> staff(Set.of()).withVersion(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- A3: edit, canBeHandledBy, isListedFor ----

    private static final MerchantId M = MerchantId.newMerchantId();
    private static final StoreId Q3 = StoreId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b3"));

    private static MerchantMember of(MerchantId merchant, MemberRole role, MemberStatus status, Set<StoreId> stores) {
        return new MerchantMember(MerchantMemberId.generateId(), merchant, UserId.of("kc-" + UUID.randomUUID()), role,
                status, 2, stores, T0, T0, LAN);
    }

    private static MerchantMember of(MemberRole role, Set<StoreId> stores) {
        return of(M, role, MemberStatus.ACTIVE, stores);
    }

    @Test
    @DisplayName("edit: new role and stores, same id, version and createdAt; only an ACTIVE MANAGER/STAFF; never to OWNER")
    void edit() {
        MerchantMember hoa = of(MemberRole.STAFF, Set.of(Q1));
        MerchantMember edited = hoa.edit(MemberRole.MANAGER, Set.of(Q1, Q2), LAN, T1);
        assertThat(edited.getId()).isEqualTo(hoa.getId());
        assertThat(edited.getRole()).isEqualTo(MemberRole.MANAGER);
        assertThat(edited.getStoreIds()).containsExactlyInAnyOrder(Q1, Q2);
        assertThat(edited.getVersion()).isEqualTo(2);
        assertThat(edited.getCreatedAt()).isEqualTo(T0);
        assertThat(edited.getUpdatedAt()).isEqualTo(T1);
        assertThat(edited.getUpdatedBy()).isEqualTo(LAN);
        assertThat(hoa.edit(MemberRole.STAFF, Set.of(), LAN, T1).getStoreIds()).isEmpty();

        assertThatThrownBy(() -> hoa.edit(MemberRole.OWNER, Set.of(), LAN, T1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> of(M, MemberRole.STAFF, MemberStatus.REMOVED, Set.of())
                .edit(MemberRole.STAFF, Set.of(Q1), LAN, T1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> of(MemberRole.OWNER, Set.of()).edit(MemberRole.MANAGER, Set.of(), LAN, T1))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("canBeHandledBy: OWNER any ACTIVE MANAGER/STAFF; MANAGER only STAFF with stores all its own; never self, OWNER, REMOVED, other merchant")
    void canBeHandledBy() {
        MerchantMember owner = of(MemberRole.OWNER, Set.of());
        MerchantMember minh = of(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember thao = of(MemberRole.MANAGER, Set.of(Q1));
        MerchantMember staffQ1 = of(MemberRole.STAFF, Set.of(Q1));
        MerchantMember staffQ1Q2 = of(MemberRole.STAFF, Set.of(Q1, Q2));
        MerchantMember staffQ1Q3 = of(MemberRole.STAFF, Set.of(Q1, Q3));
        MerchantMember staffNone = of(MemberRole.STAFF, Set.of());
        MerchantMember removed = of(M, MemberRole.STAFF, MemberStatus.REMOVED, Set.of());
        MerchantMember staff = staffQ1;
        MerchantMember removedManager = of(M, MemberRole.MANAGER, MemberStatus.REMOVED, Set.of());
        MerchantMember foreignStaff = of(MerchantId.newMerchantId(), MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1));
        MerchantMember foreignOwner = of(MerchantId.newMerchantId(), MemberRole.OWNER, MemberStatus.ACTIVE, Set.of());

        // OWNER
        assertThat(minh.canBeHandledBy(owner)).isTrue();
        assertThat(staffNone.canBeHandledBy(owner)).isTrue();
        assertThat(staffQ1Q3.canBeHandledBy(owner)).isTrue();
        assertThat(owner.canBeHandledBy(owner)).isFalse();
        assertThat(removed.canBeHandledBy(owner)).isFalse();
        assertThat(foreignStaff.canBeHandledBy(owner)).isFalse();
        assertThat(minh.canBeHandledBy(foreignOwner)).isFalse();
        // MANAGER
        assertThat(staffQ1.canBeHandledBy(minh)).isTrue();
        assertThat(staffQ1Q2.canBeHandledBy(minh)).isTrue();
        assertThat(staffQ1Q2.canBeHandledBy(thao)).isFalse();
        assertThat(staffQ1Q3.canBeHandledBy(minh)).isFalse();
        assertThat(staffNone.canBeHandledBy(minh)).isFalse();
        assertThat(thao.canBeHandledBy(minh)).isFalse();
        assertThat(owner.canBeHandledBy(minh)).isFalse();
        assertThat(minh.canBeHandledBy(minh)).isFalse();
        assertThat(removed.canBeHandledBy(minh)).isFalse();
        // STAFF and REMOVED actors handle nobody
        assertThat(staffQ1Q2.canBeHandledBy(staff)).isFalse();
        assertThat(staffQ1.canBeHandledBy(removedManager)).isFalse();
        assertThat(staffQ1.canBeHandledBy(of(M, MemberRole.OWNER, MemberStatus.REMOVED, Set.of()))).isFalse();
    }

    @Test
    @DisplayName("isListedFor: OWNER sees every ACTIVE member incl. itself; MANAGER itself and the STAFF it may handle; never REMOVED or another merchant")
    void isListedFor() {
        MerchantMember owner = of(MemberRole.OWNER, Set.of());
        MerchantMember minh = of(MemberRole.MANAGER, Set.of(Q1, Q2));
        MerchantMember thao = of(MemberRole.MANAGER, Set.of(Q1));
        MerchantMember staffQ1 = of(MemberRole.STAFF, Set.of(Q1));
        MerchantMember staffQ1Q3 = of(MemberRole.STAFF, Set.of(Q1, Q3));
        MerchantMember staffNone = of(MemberRole.STAFF, Set.of());
        MerchantMember removed = of(M, MemberRole.STAFF, MemberStatus.REMOVED, Set.of());
        MerchantMember foreign = of(MerchantId.newMerchantId(), MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1));

        assertThat(owner.isListedFor(owner)).isTrue();
        assertThat(minh.isListedFor(owner)).isTrue();
        assertThat(staffNone.isListedFor(owner)).isTrue();
        assertThat(removed.isListedFor(owner)).isFalse();
        assertThat(foreign.isListedFor(owner)).isFalse();

        assertThat(minh.isListedFor(minh)).isTrue();
        assertThat(staffQ1.isListedFor(minh)).isTrue();
        assertThat(owner.isListedFor(minh)).isFalse();
        assertThat(thao.isListedFor(minh)).isFalse();
        assertThat(staffQ1Q3.isListedFor(minh)).isFalse();
        assertThat(staffNone.isListedFor(minh)).isFalse();
        assertThat(removed.isListedFor(minh)).isFalse();
    }
}
