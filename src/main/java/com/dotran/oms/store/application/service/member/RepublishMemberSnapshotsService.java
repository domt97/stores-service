package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.RepublishResultDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.MemberRef;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.application.usecase.member.RepublishMemberSnapshotsUseCase;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Publishes members' current snapshots again (the repair for a lost replication slot or a dead-lettered event, master
 * plan §6): by member id after the cursor, at most {@value #BATCH} members or {@link #BUDGET} per call, one transaction
 * per member (row locked, version + 1, snapshot in the outbox; {@code updated_by_user_id} is left: no content changes).
 * Not {@code @Transactional}. A member whose lock wait runs out <b>stops the call</b> with the cursor before it
 * ({@code busy}), so no member is ever passed over. Safe to run twice: each call only re-sends the current state.
 */
@UseCase
@Slf4j
public class RepublishMemberSnapshotsService implements RepublishMemberSnapshotsUseCase {

    static final int BATCH = 500;
    static final Duration BUDGET = Duration.ofSeconds(5);
    static final int TX_TIMEOUT_SECONDS = 5;
    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);

    private final MerchantMemberRepository members;
    private final OutboxEventRepository outbox;
    private final OutboxEventHelper events;
    private final Clock clock;
    private final TransactionTemplate tx;

    public RepublishMemberSnapshotsService(MerchantMemberRepository members, OutboxEventRepository outbox,
                                           OutboxEventHelper events, Clock clock,
                                           PlatformTransactionManager transactionManager) {
        this.members = members;
        this.outbox = outbox;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setTimeout(TX_TIMEOUT_SECONDS);
    }

    @Override
    public RepublishResultDto republish(RepublishMembersCmd cmd) {
        long deadline = clock.millis() + BUDGET.toMillis();
        List<MemberRef> refs = members.pageIds(cmd.merchantId(), cmd.after(), BATCH);
        UUID cursor = cmd.after();
        int published = 0;
        for (MemberRef ref : refs) {
            if (published > 0 && clock.millis() >= deadline) {
                return done(published, cursor, false, "budget");
            }
            try {
                tx.executeWithoutResult(status -> publishOne(ref));
            } catch (RuntimeException e) {
                if (MemberDbFailures.isBusy(e)) {
                    log.warn("Republish stopped at a busy member: memberId={} published={}",
                            ref.memberId().getValue(), published);
                    return done(published, cursor, true, "busy");
                }
                throw e;
            }
            published++;
            cursor = ref.memberId().getValue();
        }
        boolean more = refs.size() == BATCH;
        return done(published, more ? cursor : null, false, more ? "batch" : "end");
    }

    private void publishOne(MemberRef ref) {
        members.applyLockTimeout(LOCK_TIMEOUT);
        MerchantMember member = members.lock(ref.memberId(), ref.merchantId()).orElse(null);
        if (member == null) {
            return; // rows are never deleted; nothing to publish
        }
        long version = members.bumpVersion(member.getId(), member.getMerchantId(), member.getVersion())
                .orElseThrow(() -> new IllegalStateException("member version changed under its row lock"));
        outbox.save(events.createMerchantMemberChangedOutboxEvent(member.withVersion(version), version));
    }

    private static RepublishResultDto done(int published, UUID cursor, boolean busy, String why) {
        log.info("Republish call ended ({}): published={} busy={}", why, published, busy);
        return new RepublishResultDto(published, cursor, busy);
    }
}
