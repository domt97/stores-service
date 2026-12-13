package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.application.usecase.member.RemoveMemberUseCase;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Removes a MANAGER or STAFF member (U1 f/g/h, U11). The same order as an edit without the request shape and the version
 * (the outcome, no access, does not depend on what else changed). The OWNER removing a REMOVED member: 200, nothing
 * written; a MANAGER: 404 (a removed STAFF holds no stores, so the MANAGER cannot see it, Q5). The store rows are deleted
 * in the same transaction (D-A4): a REMOVED member holding stores cannot be read back, so every later lock of it would
 * fail.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class RemoveMemberService implements RemoveMemberUseCase {

    private final MerchantMemberRepository members;
    private final OutboxEventRepository outbox;
    private final OutboxEventHelper events;
    private final Clock clock;

    @Override
    @Transactional(timeout = 10)
    public RemovedMemberDto remove(MerchantId merchantId, MerchantMemberId memberId, UserId actorUser) {
        try {
            MemberTargetLocks.Locked locked = MemberTargetLocks.lock(members, merchantId, actorUser, memberId);
            MerchantMember actor = locked.actor();
            Optional<MerchantMember> current = locked.target();
            if (actor.isActiveOwner() && current.isPresent() && current.get().getStatus() == MemberStatus.REMOVED) {
                log.info("Member remove repeated: memberId={}, nothing written", memberId.getValue());
                return dto(current.get());
            }
            MerchantMember target = MerchantAccessPolicy.requireHandled(actor, current);
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            MerchantMember removed = target.remove(actorUser, now);
            long written = members.update(removed, target.getVersion())
                    .orElseThrow(() -> new IllegalStateException("member version changed under its row lock"));
            members.deleteStores(removed.getId(), removed.getMerchantId());
            MerchantMember saved = removed.withVersion(written);
            outbox.save(events.createMerchantMemberChangedOutboxEvent(saved, written));
            log.info("Member removed: merchantId={} memberId={} role={} version={}", merchantId.getValue(),
                    saved.getId().getValue(), saved.getRole(), written);
            return dto(saved);
        } catch (RuntimeException e) {
            throw MemberDbFailures.translate(e);
        }
    }

    private static RemovedMemberDto dto(MerchantMember m) {
        return new RemovedMemberDto(m.getId().getValue(), m.getStatus().name(), m.getVersion());
    }
}
