package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Member helpers: user ids, lock order, busy classification")
class MemberHelpersTest {

    @Test
    @DisplayName("MemberUserIds: what order-service accepts; never echoes the value")
    void userIds() {
        assertThat(MemberUserIds.valid("kc-7f3a")).isTrue();
        assertThat(MemberUserIds.valid("x".repeat(255))).isTrue();
        assertThat(MemberUserIds.valid("x".repeat(256))).isFalse();
        assertThat(MemberUserIds.valid("")).isFalse();
        assertThat(MemberUserIds.valid(null)).isFalse();
        assertThat(MemberUserIds.valid("a\u0001b")).isFalse();
        assertThat(MemberUserIds.valid("a\uD800b")).isFalse();     // unpaired surrogate: UserId.isValid accepts it
        assertThat(MemberUserIds.valid("a\uDE00\uD83Db")).isFalse(); // reversed pair
        assertThat(MemberUserIds.valid("a😀b")).isTrue();  // a valid pair, as order-service accepts
        assertThatThrownBy(() -> MemberUserIds.require("secret\u0001"))
                .isInstanceOf(ValidationException.class).hasMessage("Invalid user id");
    }

    @Test
    @DisplayName("MemberLocks: lowercase uuid string order (= Postgres), not UUID.compareTo; distinct; nulls dropped")
    void lockOrder() {
        // UUID.compareTo compares signed longs: 8000… sorts before 0000… there; as text (and in Postgres) it is after.
        MerchantMemberId high = MerchantMemberId.of(UUID.fromString("80000000-0000-0000-0000-000000000000"));
        MerchantMemberId low = MerchantMemberId.of(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        assertThat(high.getValue().compareTo(low.getValue())).isNegative();

        assertThat(MemberLocks.order(Arrays.asList(high, null, low, high))).containsExactly(low, high);
    }

    @Test
    @DisplayName("MemberLocks.plan: lock order, one entry per row, a row named twice gets the stronger mode")
    void lockPlan() {
        MerchantMemberId high = MerchantMemberId.of(UUID.fromString("80000000-0000-0000-0000-000000000000"));
        MerchantMemberId low = MerchantMemberId.of(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        java.util.Map<MerchantMemberId, MemberLocks.Mode> wanted = new java.util.HashMap<>();
        wanted.put(high, MemberLocks.Mode.SHARE);
        wanted.put(low, MemberLocks.Mode.NO_KEY_UPDATE);
        assertThat(MemberLocks.plan(wanted)).containsExactly(new MemberLocks.Lock(low, MemberLocks.Mode.NO_KEY_UPDATE),
                new MemberLocks.Lock(high, MemberLocks.Mode.SHARE));
        java.util.Map<MerchantMemberId, MemberLocks.Mode> one = new java.util.HashMap<>();
        one.put(low, MemberLocks.Mode.SHARE);
        one.merge(low, MemberLocks.Mode.NO_KEY_UPDATE, (a, b) -> MemberLocks.Mode.NO_KEY_UPDATE);
        assertThat(MemberLocks.plan(one)).containsExactly(new MemberLocks.Lock(low, MemberLocks.Mode.NO_KEY_UPDATE));
    }

    @Test
    @DisplayName("isUniqueViolation by constraint: read from the Postgres error fields, not the message")
    void uniqueByConstraint() {
        RuntimeException member = new DataIntegrityViolationException("x", com.dotran.oms.store.support.PgErrors.uniqueViolation("uk_merchant_members_merchant_user"));
        RuntimeException other = new DataIntegrityViolationException("x", com.dotran.oms.store.support.PgErrors.uniqueViolation("uk_merchant_invitations_code_hash"));
        assertThat(MemberDbFailures.isUniqueViolation(member, "uk_merchant_members_merchant_user")).isTrue();
        assertThat(MemberDbFailures.isUniqueViolation(other, "uk_merchant_members_merchant_user")).isFalse();
        RuntimeException textOnly = new DataIntegrityViolationException("x",
                new SQLException("uk_merchant_members_merchant_user", "23505"));
        assertThat(MemberDbFailures.isUniqueViolation(textOnly, "uk_merchant_members_merchant_user")).isFalse();
    }

    @Test
    @DisplayName("MemberDbFailures: lock timeout, deadlock, statement cancel and transaction timeout are busy; others not")
    void busy() {
        for (String state : List.of("55P03", "40P01", "57014")) {
            RuntimeException e = new UncategorizedSQLException("x", "sql", new SQLException("x", state));
            assertThat(MemberDbFailures.isBusy(e)).as(state).isTrue();
            assertThat(MemberDbFailures.translate(e)).isInstanceOf(MemberBusyException.class).hasCause(e);
        }
        assertThat(MemberDbFailures.translate(new TransactionTimedOutException("x")))
                .isInstanceOf(MemberBusyException.class);
        RuntimeException other = new IllegalStateException("x");
        assertThat(MemberDbFailures.translate(other)).isSameAs(other);
        RuntimeException unique = new DataIntegrityViolationException("x", new SQLException("dup", "23505"));
        assertThat(MemberDbFailures.isBusy(unique)).isFalse();
        assertThat(MemberDbFailures.isUniqueViolation(unique)).isTrue();
        assertThat(MemberDbFailures.isUniqueViolation(other)).isFalse();
    }
}
