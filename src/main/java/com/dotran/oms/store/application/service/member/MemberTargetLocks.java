package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.experimental.UtilityClass;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The first half of a member edit or removal (U1 f/g/h, M5, master plan §6): the actor ACTIVE (404) and not STAFF (403)
 * and not the target (403, U1 h) — all before any lock, so STAFF and a member acting on itself never learn more — then
 * the actor {@code FOR SHARE} and the target {@code FOR NO KEY UPDATE} in {@link MemberLocks} order, one statement per
 * row, and the actor's checks again on its locked row. Never the merchant row, never an invitation: so it cannot wait in a
 * cycle with a transfer (merchant row first) or an accept or revoke (invitation first).
 */
@UtilityClass
public class MemberTargetLocks {

    public static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);

    /** The actor and the target as locked; the target is empty when absent or of another merchant. */
    public record Locked(MerchantMember actor, Optional<MerchantMember> target) {
    }

    public static Locked lock(MerchantMemberRepository members, MerchantId merchantId, UserId actorUser,
                              MerchantMemberId targetId) {
        members.applyLockTimeout(LOCK_TIMEOUT);
        MerchantMember actor = MerchantAccessPolicy.requireActive(members.findActive(merchantId, actorUser));
        MerchantAccessPolicy.requireInviterRole(actor);
        if (actor.getId().equals(targetId)) {
            throw new ForbiddenException();
        }
        Map<MerchantMemberId, MemberLocks.Mode> wanted = new HashMap<>();
        wanted.put(actor.getId(), MemberLocks.Mode.SHARE);
        wanted.put(targetId, MemberLocks.Mode.NO_KEY_UPDATE);
        Map<MerchantMemberId, MerchantMember> locked = new HashMap<>();
        for (MemberLocks.Lock lock : MemberLocks.plan(wanted)) {
            Optional<MerchantMember> row = lock.mode() == MemberLocks.Mode.SHARE
                    ? members.lockShared(lock.id(), merchantId)
                    : members.lock(lock.id(), merchantId);
            row.ifPresent(m -> locked.put(lock.id(), m));
        }
        MerchantMember lockedActor = MerchantAccessPolicy.requireActive(Optional.ofNullable(locked.get(actor.getId())));
        MerchantAccessPolicy.requireInviterRole(lockedActor);
        return new Locked(lockedActor, Optional.ofNullable(locked.get(targetId)));
    }
}
