package com.dotran.oms.store.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("MerchantInvitation")
class MerchantInvitationTest {

    private static final Instant T0 = Instant.parse("2026-12-13T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final StoreId Q1 = StoreId.of(UUID.randomUUID());
    private static final StoreId Q2 = StoreId.of(UUID.randomUUID());

    private static MerchantMember member(MemberRole role, MemberStatus status, Set<StoreId> stores) {
        return new MerchantMember(MerchantMemberId.generateId(), M, UserId.of("kc-x"), role, status, 0,
                status == MemberStatus.ACTIVE && role != MemberRole.OWNER ? stores : Set.of(), T0, T0, UserId.of("kc-x"));
    }

    private static MerchantInvitation invitation(MemberRole role, Set<StoreId> stores) {
        return MerchantInvitation.create(M, role, stores, MerchantMemberId.generateId(), T0);
    }

    @Test
    @DisplayName("PENDING, valid 7 days, never for an OWNER; > 100 stores refused with 400")
    void create() {
        MerchantInvitation i = invitation(MemberRole.STAFF, Set.of(Q1));
        assertThat(i.getStatus()).isEqualTo(InvitationStatus.PENDING);
        assertThat(i.getExpiresAt()).isEqualTo(T0.plus(Duration.ofDays(7)));
        assertThatThrownBy(() -> invitation(MemberRole.OWNER, Set.of())).isInstanceOf(ValidationException.class);
        Set<StoreId> many = IntStream.range(0, 101).mapToObj(n -> StoreId.of(UUID.randomUUID())).collect(Collectors.toSet());
        assertThatThrownBy(() -> invitation(MemberRole.STAFF, many)).isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("expiry: EXPIRED shown for a PENDING one at or after expiresAt; other statuses unchanged")
    void expiry() {
        MerchantInvitation i = invitation(MemberRole.STAFF, Set.of(Q1));
        assertThat(i.visibleStatus(T0.plus(Duration.ofDays(7)).minusMillis(1))).isEqualTo("PENDING");
        assertThat(i.visibleStatus(T0.plus(Duration.ofDays(7)))).isEqualTo("EXPIRED");
        MerchantInvitation revoked = new MerchantInvitation(i.getId(), M, MemberRole.STAFF, Set.of(Q1),
                InvitationStatus.REVOKED, i.getExpiresAt(), i.getCreatedBy(), null, i.getCreatedBy(), T0, T0);
        assertThat(revoked.visibleStatus(T0.plus(Duration.ofDays(30)))).isEqualTo("REVOKED");
    }

    @Test
    @DisplayName("couldBeCreatedBy: ACTIVE OWNER any; MANAGER only STAFF with ≥ 1 store all held; STAFF and REMOVED never")
    void couldBeCreatedBy() {
        MerchantMember owner = member(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of());
        MerchantMember manager = member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1));
        MerchantMember staff = member(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1, Q2));
        MerchantMember removedOwner = member(MemberRole.OWNER, MemberStatus.REMOVED, Set.of());

        assertThat(invitation(MemberRole.MANAGER, Set.of()).couldBeCreatedBy(owner)).isTrue();
        assertThat(invitation(MemberRole.STAFF, Set.of(Q1, Q2)).couldBeCreatedBy(owner)).isTrue();
        assertThat(invitation(MemberRole.STAFF, Set.of(Q1)).couldBeCreatedBy(manager)).isTrue();
        assertThat(invitation(MemberRole.STAFF, Set.of(Q1, Q2)).couldBeCreatedBy(manager)).as("superset").isFalse();
        assertThat(invitation(MemberRole.STAFF, Set.of()).couldBeCreatedBy(manager)).as("empty, U11").isFalse();
        assertThat(invitation(MemberRole.MANAGER, Set.of(Q1)).couldBeCreatedBy(manager)).as("MANAGER role").isFalse();
        assertThat(invitation(MemberRole.STAFF, Set.of(Q1)).couldBeCreatedBy(staff)).isFalse();
        assertThat(invitation(MemberRole.STAFF, Set.of(Q1)).couldBeCreatedBy(removedOwner)).isFalse();
        MerchantMember otherOwner = new MerchantMember(MerchantMemberId.generateId(), MerchantId.of(UUID.randomUUID()),
                UserId.of("kc-y"), MemberRole.OWNER, MemberStatus.ACTIVE, 0, Set.of(), T0, T0, UserId.of("kc-y"));
        assertThat(invitation(MemberRole.STAFF, Set.of(Q1)).couldBeCreatedBy(otherOwner)).as("other merchant").isFalse();
    }

    @Test
    @DisplayName("holdsAll: the OWNER holds every store; others only their own")
    void holdsAll() {
        assertThat(member(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of()).holdsAll(Set.of(Q1, Q2))).isTrue();
        assertThat(member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1)).holdsAll(Set.of(Q1))).isTrue();
        assertThat(member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1)).holdsAll(Set.of(Q1, Q2))).isFalse();
    }
}
