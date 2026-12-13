package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.service.member.MemberDbFailures;
import com.dotran.oms.store.application.service.member.MerchantAccessPolicy;
import com.dotran.oms.store.application.usecase.invitation.RevokeInvitationUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.model.MerchantInvitation;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Revokes an invitation (U13, U15). The actor is checked <b>before</b> any invitation is read or locked, so a non-member
 * or STAFF never learns whether an id exists. Then the invitation {@code FOR UPDATE}, then the actor {@code FOR SHARE}
 * (master plan §6 order) and the checks again on the locked row. The OWNER revokes any invitation; a MANAGER only one it
 * could create now (else the same 404 as an unknown id). PENDING (also expired) → REVOKED; REVOKED → nothing written;
 * ACCEPTED → 409 {@code INVITATION_USED}. The creator's state is not checked.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class RevokeInvitationService implements RevokeInvitationUseCase {

    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);

    private final MerchantMemberRepository members;
    private final MerchantInvitationRepository invitations;
    private final Clock clock;

    @Override
    @Transactional(timeout = 10)
    public String revoke(MerchantId merchantId, UUID invitationId, UserId actor) {
        try {
            members.applyLockTimeout(LOCK_TIMEOUT);
            MerchantMember member = MerchantAccessPolicy.requireActive(members.findActive(merchantId, actor));
            MerchantAccessPolicy.requireInviterRole(member);
            MerchantInvitation invitation = invitations.lockById(invitationId, merchantId)
                    .orElseThrow(RevokeInvitationService::notFound);
            MerchantMember locked = MerchantAccessPolicy.requireActive(members.lockShared(member.getId(), merchantId));
            MerchantAccessPolicy.requireInviterRole(locked);
            if (locked.getRole() == MemberRole.MANAGER && !invitation.couldBeCreatedBy(locked)) {
                throw notFound();
            }
            switch (invitation.getStatus()) {
                case REVOKED -> log.info("Invitation revoke repeated: invitationId={}, nothing written", invitationId);
                case ACCEPTED -> throw MemberConflictException.invitationUsed();
                case PENDING -> {
                    if (!invitations.revoke(invitationId, merchantId, locked.getId(),
                            clock.instant().truncatedTo(ChronoUnit.MICROS))) {
                        throw new IllegalStateException("invitation status changed under its row lock");
                    }
                    log.info("Invitation revoked: invitationId={} merchantId={} byMemberId={}", invitationId,
                            merchantId.getValue(), locked.getId().getValue());
                }
            }
            return InvitationStatus.REVOKED.name();
        } catch (RuntimeException e) {
            throw MemberDbFailures.translate(e);
        }
    }

    private static MemberAccessNotFoundException notFound() {
        return new MemberAccessNotFoundException(Constants.ERROR_MSG_INVITATION_NOT_FOUND);
    }
}
