package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.dto.member.OwnerAssignmentDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.application.usecase.member.AssignMerchantOwnerUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.exception.OwnerConflictException;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The platform admin assigns a merchant's OWNER or transfers it (BR-MER-08, U10, T9), in one transaction:
 * <ol>
 *   <li>the merchant row {@code FOR NO KEY UPDATE} (serialises assignments; member inserts can still run),</li>
 *   <li>the current OWNER's and the target's rows locked in {@link MemberLocks} order; every decision uses the rows as
 *   locked,</li>
 *   <li>the target already the OWNER → nothing written (D-A3); otherwise the old OWNER → REMOVED <b>first</b> (the
 *   one-OWNER index is checked per row and cannot be deferred), then the target promoted or inserted; one snapshot per
 *   changed member, in the outbox.</li>
 * </ol>
 * A concurrent write of the target's row (its insert hits 23505) → 409 {@code OWNER_CONFLICT}; a lock wait that runs out
 * → 503 {@code MEMBER_BUSY}; nothing is written in either case. Ignores the merchant's status (Q35).
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class AssignMerchantOwnerService implements AssignMerchantOwnerUseCase {

    static final int TIMEOUT_SECONDS = 10;
    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);

    private final MerchantMemberRepository members;
    private final OutboxEventRepository outbox;
    private final OutboxEventHelper events;
    private final Clock clock;

    @Override
    @Transactional(timeout = TIMEOUT_SECONDS)
    public OwnerAssignmentDto assign(AssignOwnerCmd cmd) {
        UserId target = MemberUserIds.require(cmd.userId());
        try {
            return assign(cmd.merchantId(), target, cmd.admin());
        } catch (RuntimeException e) {
            if (MemberDbFailures.isUniqueViolation(e)) {
                throw new OwnerConflictException();
            }
            throw MemberDbFailures.translate(e);
        }
    }

    private OwnerAssignmentDto assign(MerchantId merchantId, UserId target, UserId admin) {
        members.applyLockTimeout(LOCK_TIMEOUT);
        if (!members.lockMerchant(merchantId)) {
            throw new NotFoundException(Constants.ERROR_MSG_MERCHANT_NOT_FOUND);
        }
        Optional<MerchantMemberId> ownerId = members.findActiveOwnerId(merchantId);
        Optional<MerchantMemberId> targetId = members.findIdByUser(merchantId, target);
        Map<MerchantMemberId, MerchantMember> locked = new HashMap<>();
        List<MerchantMemberId> toLock = new ArrayList<>();
        ownerId.ifPresent(toLock::add);
        targetId.ifPresent(toLock::add);
        for (MerchantMemberId id : MemberLocks.order(toLock)) {
            members.lock(id, merchantId).ifPresent(m -> locked.put(id, m));
        }
        MerchantMember owner = ownerId.map(locked::get).filter(MerchantMember::isActiveOwner).orElse(null);
        MerchantMember targetRow = targetId.map(locked::get).orElse(null);

        if (targetRow != null && targetRow.isActiveOwner()) {
            log.info("Owner assignment repeated: merchantId={} memberId={}, nothing written",
                    merchantId.getValue(), targetRow.getId().getValue());
            return dto(targetRow, false);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (owner != null) {
            MerchantMember removed = write(owner.remove(admin, now), owner.getVersion());
            log.info("Owner transfer: old owner removed: merchantId={} memberId={} version={}",
                    merchantId.getValue(), removed.getId().getValue(), removed.getVersion());
        }
        MerchantMember newOwner;
        if (targetRow != null) {
            newOwner = write(targetRow.promoteToOwner(admin, now), targetRow.getVersion());
        } else {
            newOwner = MerchantMember.newOwner(merchantId, target, admin, now);
            members.insert(newOwner);
            outbox.save(events.createMerchantMemberChangedOutboxEvent(newOwner, 0));
        }
        log.info("Owner assigned: merchantId={} memberId={} version={}", merchantId.getValue(),
                newOwner.getId().getValue(), newOwner.getVersion());
        return dto(newOwner, true);
    }

    /** Guarded update of a locked row, its store rows deleted, its snapshot in the outbox. */
    private MerchantMember write(MerchantMember changed, long lockedVersion) {
        long version = members.update(changed, lockedVersion)
                .orElseThrow(() -> new IllegalStateException("member version changed under its row lock"));
        members.deleteStores(changed.getId(), changed.getMerchantId());
        MerchantMember written = changed.withVersion(version);
        outbox.save(events.createMerchantMemberChangedOutboxEvent(written, version));
        return written;
    }

    private static OwnerAssignmentDto dto(MerchantMember m, boolean changed) {
        return new OwnerAssignmentDto(m.getId().getValue(), m.getMerchantId().getValue(), m.getUserId().getValue(),
                m.getRole().name(), m.getVersion(), changed);
    }
}
