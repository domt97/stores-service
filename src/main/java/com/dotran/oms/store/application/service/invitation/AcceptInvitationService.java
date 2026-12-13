package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.application.service.member.MemberDbFailures;
import com.dotran.oms.store.application.service.member.MemberLocks;
import com.dotran.oms.store.application.service.member.MemberUserIds;
import com.dotran.oms.store.application.usecase.invitation.AcceptInvitationUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.model.MerchantInvitation;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.store.domain.valueobject.InvitationCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A signed-in user accepts an invitation (U1 c, U10, U12, U13), in one transaction:
 * <ol>
 *   <li>the code's shape and the user id (400, never echoed);</li>
 *   <li>the invitation by its code hash, {@code FOR UPDATE} (unknown, revoked or expired → 404; accepted → 409
 *   INVITATION_USED, also on a retry after a lost 200);</li>
 *   <li>the creator {@code FOR SHARE} and the accepter {@code FOR NO KEY UPDATE}, one row each in {@link MemberLocks}
 *   order (one row in the stronger mode when they are the same); decisions on the rows as locked;</li>
 *   <li>U12: the creator could still create this invitation, else 409 INVITATION_INVALID;</li>
 *   <li>the accepter: ACTIVE → 409 ALREADY_MEMBER; REMOVED → rejoins (same id, version + 1); none → a new member
 *   (version 0); its stores; its MerchantMemberChanged snapshot; the invitation ACCEPTED.</li>
 * </ol>
 * Any refusal writes nothing (the invitation stays PENDING). Never the merchant row (master plan §6, C-L1); ignores the
 * merchant's status (Q35). The code and the user's subject are never logged.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class AcceptInvitationService implements AcceptInvitationUseCase {

    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);
    static final String MEMBER_UNIQUE = "uk_merchant_members_merchant_user";

    private final MerchantInvitationRepository invitations;
    private final MerchantMemberRepository members;
    private final OutboxEventRepository outbox;
    private final OutboxEventHelper events;
    private final Clock clock;

    @Override
    @Transactional(timeout = 10)
    public AcceptedInvitationDto accept(AcceptInvitationCmd cmd) {
        InvitationCode code = InvitationCode.parse(cmd.code());
        UserId user = MemberUserIds.require(cmd.user().getValue());
        try {
            return accept(code, user);
        } catch (RuntimeException e) {
            if (MemberDbFailures.isUniqueViolation(e, MEMBER_UNIQUE)) {
                throw MemberConflictException.alreadyMember();
            }
            throw MemberDbFailures.translate(e);
        }
    }

    private AcceptedInvitationDto accept(InvitationCode code, UserId user) {
        members.applyLockTimeout(LOCK_TIMEOUT);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        MerchantInvitation invitation = invitations.lockByCodeHash(code.hash())
                .orElseThrow(AcceptInvitationService::notFound);
        if (invitation.getStatus() == InvitationStatus.ACCEPTED) {
            throw MemberConflictException.invitationUsed();
        }
        if (invitation.getStatus() == InvitationStatus.REVOKED || invitation.isExpired(now)) {
            throw notFound();
        }

        Optional<MerchantMemberId> accepterId = members.findIdByUser(invitation.getMerchantId(), user);
        Map<MerchantMemberId, MemberLocks.Mode> wanted = new HashMap<>();
        wanted.put(invitation.getCreatedBy(), MemberLocks.Mode.SHARE);
        accepterId.ifPresent(id -> wanted.merge(id, MemberLocks.Mode.NO_KEY_UPDATE,
                (a, b) -> MemberLocks.Mode.NO_KEY_UPDATE));
        Map<MerchantMemberId, MerchantMember> locked = new HashMap<>();
        for (MemberLocks.Lock lock : MemberLocks.plan(wanted)) {
            Optional<MerchantMember> row = lock.mode() == MemberLocks.Mode.SHARE
                    ? members.lockShared(lock.id(), invitation.getMerchantId())
                    : members.lock(lock.id(), invitation.getMerchantId());
            row.ifPresent(m -> locked.put(lock.id(), m));
        }

        MerchantMember creator = locked.get(invitation.getCreatedBy());
        if (creator == null || !invitation.couldBeCreatedBy(creator)) {
            log.info("Invitation invalid at accept: invitationId={} creatorMemberId={}", invitation.getId(),
                    invitation.getCreatedBy().getValue());
            throw MemberConflictException.invitationInvalid();
        }
        MerchantMember existing = accepterId.map(locked::get).orElse(null);
        if (existing != null && existing.isActive()) {
            throw MemberConflictException.alreadyMember();
        }

        MerchantMember member;
        long version;
        if (existing != null) {
            MerchantMember rejoined = existing.rejoin(invitation.getRole(), invitation.getStoreIds(), user, now);
            version = members.update(rejoined, existing.getVersion())
                    .orElseThrow(() -> new IllegalStateException("member version changed under its row lock"));
            members.deleteStores(rejoined.getId(), rejoined.getMerchantId());
            member = rejoined.withVersion(version);
        } else {
            member = MerchantMember.newMember(invitation.getMerchantId(), user, invitation.getRole(),
                    invitation.getStoreIds(), user, now);
            members.insert(member);
            version = 0;
        }
        members.insertStores(member);
        outbox.save(events.createMerchantMemberChangedOutboxEvent(member, version));
        if (!invitations.accept(invitation.getId(), invitation.getMerchantId(), user.getValue(), now)) {
            throw new IllegalStateException("invitation status changed under its row lock");
        }
        log.info("Invitation accepted: invitationId={} merchantId={} memberId={} creatorMemberId={} rejoined={}",
                invitation.getId(), invitation.getMerchantId().getValue(), member.getId().getValue(),
                creator.getId().getValue(), existing != null);
        return new AcceptedInvitationDto(member.getId().getValue(), member.getMerchantId().getValue(),
                member.getRole().name(), member.snapshotStoreIds().stream().map(StoreId::getValue).toList());
    }

    private static MemberAccessNotFoundException notFound() {
        return new MemberAccessNotFoundException(Constants.ERROR_MSG_INVITATION_NOT_FOUND);
    }
}
