package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.RepublishResultDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.MemberRef;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.event.OutboxEvent;
import com.dotran.oms.store.domain.model.MerchantMember;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("RepublishMemberSnapshotsService")
class RepublishMemberSnapshotsServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-12T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final UserId ADMIN = UserId.of("kc-admin");

    @Mock private MerchantMemberRepository members;
    @Mock private OutboxEventRepository outbox;
    @Mock private OutboxEventHelper events;
    @Mock private PlatformTransactionManager txManager;
    private MovingClock clock;
    private RepublishMemberSnapshotsService service;

    /** Advances by {@code step} on every read. */
    static final class MovingClock extends Clock {
        private Instant now = T0;
        private long stepMillis;

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { Instant n = now; now = now.plusMillis(stepMillis); return n; }
    }

    @BeforeEach
    void setUp() {
        clock = new MovingClock();
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new RepublishMemberSnapshotsService(members, outbox, events, clock, txManager);
        when(events.createMerchantMemberChangedOutboxEvent(any(), anyLong())).thenAnswer(inv -> mock(OutboxEvent.class));
    }

    private List<MemberRef> refs(int n) {
        return IntStream.range(0, n).mapToObj(i -> {
            MerchantMemberId id = MerchantMemberId.of(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", i + 1)));
            MerchantMember m = new MerchantMember(id, M, UserId.of("kc-" + i), MemberRole.OWNER, MemberStatus.ACTIVE, 3,
                    Set.of(), T0, T0, UserId.of("kc-author"));
            when(members.lock(id, M)).thenReturn(Optional.of(m));
            when(members.bumpVersion(id, M, 3)).thenReturn(Optional.of(4L));
            return new MemberRef(id, M);
        }).toList();
    }

    private static UncategorizedSQLException lockTimeout() {
        return new UncategorizedSQLException("lock", "SELECT", new SQLException("lock timeout", "55P03"));
    }

    @Test
    @DisplayName("fewer than a batch: all published at version + 1, author kept, done (nextCursor null, not busy)")
    void allDone() {
        List<MemberRef> refs = refs(3);
        when(members.pageIds(null, null, 500)).thenReturn(refs);

        RepublishResultDto result = service.republish(new RepublishMembersCmd(null, null, ADMIN));

        assertThat(result).isEqualTo(new RepublishResultDto(3, null, false));
        ArgumentCaptor<MerchantMember> published = ArgumentCaptor.forClass(MerchantMember.class);
        verify(events, times(3)).createMerchantMemberChangedOutboxEvent(published.capture(), eq(4L));
        assertThat(published.getAllValues()).allMatch(m -> m.getUpdatedBy().equals(UserId.of("kc-author")));
        verify(members, never()).update(any(), anyLong()); // republish never rewrites the content or its author
    }

    @Test
    @DisplayName("a busy member stops the call: the cursor is the last published one, busy; the busy one is not passed")
    void busyStops() {
        List<MemberRef> refs = refs(3);
        when(members.pageIds(M, null, 500)).thenReturn(refs);
        when(members.lock(refs.get(1).memberId(), M)).thenThrow(lockTimeout());

        RepublishResultDto result = service.republish(new RepublishMembersCmd(M, null, ADMIN));

        assertThat(result).isEqualTo(new RepublishResultDto(1, refs.get(0).memberId().getValue(), true));
        verify(members, never()).lock(refs.get(2).memberId(), M);
    }

    @Test
    @DisplayName("a busy FIRST member: nothing published, the cursor stays the request's after, busy (never 'done')")
    void busyFirst() {
        UUID after = UUID.fromString("00000000-0000-0000-0000-000000000000");
        List<MemberRef> refs = refs(2);
        when(members.pageIds(null, after, 500)).thenReturn(refs);
        when(members.lock(refs.get(0).memberId(), M)).thenThrow(lockTimeout());

        RepublishResultDto result = service.republish(new RepublishMembersCmd(null, after, ADMIN));

        assertThat(result).isEqualTo(new RepublishResultDto(0, after, true));
    }

    @Test
    @DisplayName("a full batch: the cursor is the last member, not done")
    void fullBatch() {
        List<MemberRef> refs = refs(500);
        when(members.pageIds(null, null, 500)).thenReturn(refs);

        RepublishResultDto result = service.republish(new RepublishMembersCmd(null, null, ADMIN));

        assertThat(result.published()).isEqualTo(500);
        assertThat(result.nextCursor()).isEqualTo(refs.get(499).memberId().getValue());
        assertThat(result.busy()).isFalse();
    }

    @Test
    @DisplayName("the 5 s budget stops the call after at least one member, with the cursor at the last published")
    void budget() {
        List<MemberRef> refs = refs(10);
        when(members.pageIds(null, null, 500)).thenReturn(refs);
        clock.stepMillis = 2_000; // 0, 2, 4, 6 s → stops before the 3rd

        RepublishResultDto result = service.republish(new RepublishMembersCmd(null, null, ADMIN));

        assertThat(result.published()).isEqualTo(3);
        assertThat(result.nextCursor()).isEqualTo(refs.get(2).memberId().getValue());
        assertThat(result.busy()).isFalse();
    }

    @Test
    @DisplayName("any other failure is not swallowed")
    void otherFailure() {
        List<MemberRef> refs = refs(1);
        when(members.pageIds(null, null, 500)).thenReturn(refs);
        when(members.bumpVersion(any(), any(), anyLong())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.republish(new RepublishMembersCmd(null, null, ADMIN)))
                .isInstanceOf(IllegalStateException.class);
    }
}
