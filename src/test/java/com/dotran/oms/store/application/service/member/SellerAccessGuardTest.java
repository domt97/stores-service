package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.model.MerchantMember;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.UncategorizedSQLException;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SellerAccessGuard (BR-USR-03, BR-USR-06)")
class SellerAccessGuardTest {

    private static final MerchantId M = MerchantId.newMerchantId();
    private static final StoreId HELD = StoreId.newStoreId();
    private static final StoreId OTHER = StoreId.newStoreId();
    private static final UserId USER = UserId.of("kc-lan");
    private static final MerchantMemberId ID = MerchantMemberId.generateId();
    private static final Duration WAIT = Duration.ofSeconds(2);

    @Mock private MerchantMemberRepository members;

    private SellerAccessGuard guard() {
        return new SellerAccessGuard(members);
    }

    private static MerchantMember member(MemberRole role, MemberStatus status, Set<StoreId> stores) {
        Instant now = Instant.parse("2026-12-23T09:00:00Z");
        return new MerchantMember(ID, M, USER, role, status, 0, stores, now, now, USER);
    }

    /** Both reads as the adapter answers them: {@code findActive} never carries the stores. */
    private void isMember(MemberRole role) {
        Set<StoreId> stores = role == MemberRole.OWNER ? Set.of() : Set.of(HELD);
        lenient().when(members.findActive(M, USER)).thenReturn(Optional.of(member(role, MemberStatus.ACTIVE, Set.of())));
        lenient().when(members.findActiveWithStores(M, USER))
                .thenReturn(Optional.of(member(role, MemberStatus.ACTIVE, stores)));
        lenient().when(members.lockSharedWithin(ID, M, WAIT))
                .thenReturn(Optional.of(member(role, MemberStatus.ACTIVE, stores)));
    }

    private static void check(String expected, ThrowingCallable call) {
        switch (expected) {
            case "ok" -> assertThatCode(call).doesNotThrowAnyException();
            case "403" -> assertThatThrownBy(call).isInstanceOf(ForbiddenException.class);
            case "store404" -> assertThatThrownBy(call).isInstanceOf(MemberAccessNotFoundException.class)
                    .hasMessage(Constants.ERROR_MSG_STORE_NOT_FOUND);
            case "merchant404" -> assertThatThrownBy(call).isInstanceOf(MemberAccessNotFoundException.class)
                    .hasMessage(Constants.ERROR_MSG_MERCHANT_NOT_FOUND);
            default -> throw new IllegalArgumentException(expected);
        }
    }

    /** The OWNER holds every id: that the store is the merchant's is the use case's own check. */
    @ParameterizedTest(name = "{0}, store held {1}: read {2}, edit {3}, create store {4}")
    @CsvSource({
            "OWNER,   true,  ok,       ok,       ok",
            "OWNER,   false, ok,       ok,       ok",
            "MANAGER, true,  ok,       ok,       403",
            "MANAGER, false, store404, store404, 403",
            "STAFF,   true,  ok,       403,      403",
            "STAFF,   false, store404, store404, 403"
    })
    @DisplayName("role × store")
    void matrix(MemberRole role, boolean held, String read, String edit, String createStore) {
        isMember(role);
        StoreId store = held ? HELD : OTHER;

        check("ok", () -> guard().requireMember(M, USER));
        check(read, () -> guard().requireStoreRead(M, store, USER));
        check(edit, () -> guard().requireStoreEditor(M, store, USER));
        check(edit, () -> guard().lockStoreEditor(M, store, USER));
        check(createStore, () -> guard().lockOwner(M, USER));
    }

    @Test
    @DisplayName("not an ACTIVE member → \"Merchant not found\" everywhere, no lock taken")
    void stranger() {
        when(members.findActive(M, USER)).thenReturn(Optional.empty());
        when(members.findActiveWithStores(M, USER)).thenReturn(Optional.empty());

        check("merchant404", () -> guard().requireMember(M, USER));
        check("merchant404", () -> guard().requireStoreRead(M, HELD, USER));
        check("merchant404", () -> guard().requireStoreEditor(M, HELD, USER));
        check("merchant404", () -> guard().lockStoreEditor(M, HELD, USER));
        check("merchant404", () -> guard().lockOwner(M, USER));
        verify(members, never()).lockSharedWithin(any(), any(), any());
    }

    @Test
    @DisplayName("writes decide on the row as locked: removed, demoted or without the store since the first read")
    void decidesOnTheLockedRow() {
        when(members.findActive(M, USER)).thenReturn(Optional.of(member(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of())));
        when(members.lockSharedWithin(ID, M, WAIT))
                .thenReturn(Optional.of(member(MemberRole.OWNER, MemberStatus.REMOVED, Set.of())))
                .thenReturn(Optional.of(member(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(HELD))))
                .thenReturn(Optional.of(member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(OTHER))))
                .thenReturn(Optional.of(member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of())));

        check("merchant404", () -> guard().lockStoreEditor(M, HELD, USER));
        check("403", () -> guard().lockStoreEditor(M, HELD, USER));
        check("store404", () -> guard().lockStoreEditor(M, HELD, USER));
        check("403", () -> guard().lockOwner(M, USER));
    }

    @Test
    @DisplayName("the lock wait runs out → MEMBER_BUSY; any other database failure is passed on unchanged")
    void busy() {
        RuntimeException down = new DataAccessResourceFailureException("connection lost");
        when(members.findActive(M, USER)).thenReturn(Optional.of(member(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of())));
        when(members.lockSharedWithin(ID, M, WAIT))
                .thenThrow(new UncategorizedSQLException("lock", "SELECT", new SQLException("lock timeout", "55P03")))
                .thenThrow(down);

        assertThatThrownBy(() -> guard().lockStoreEditor(M, HELD, USER)).isInstanceOf(MemberBusyException.class);
        assertThatThrownBy(() -> guard().lockOwner(M, USER)).isSameAs(down);
    }

    @Test
    @DisplayName("no actor (a command built without it) fails at once: never treated as allowed")
    void missingActor() {
        for (ThrowingCallable call : new ThrowingCallable[]{
                () -> guard().requireMember(M, null),
                () -> guard().requireStoreRead(M, HELD, null),
                () -> guard().requireStoreEditor(M, HELD, null),
                () -> guard().lockStoreEditor(M, HELD, null),
                () -> guard().lockOwner(M, null)}) {
            assertThatThrownBy(call).isInstanceOf(NullPointerException.class).hasMessage("actor");
        }
        verifyNoInteractions(members);
    }
}
