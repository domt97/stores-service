package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.CreatedInvitationDto;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.service.member.MemberDbFailures;
import com.dotran.oms.store.application.service.member.MerchantAccessPolicy;
import com.dotran.oms.store.application.usecase.invitation.CreateInvitationUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A member invites someone to join its merchant as MANAGER or STAFF (BR-MER-07, U1 d/g/j, U11, U13). Order: the request
 * shape (400) → the actor ACTIVE (404) → the actor's row {@code FOR SHARE} and every check again on it (M5: a transfer
 * or an edit of the actor waits, or happens first) → the policy (403/404) → the OWNER's stores exist in the merchant
 * (404) → insert. Writes only the invitation: no member, no event. The code is returned once and never logged.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class CreateInvitationService implements CreateInvitationUseCase {

    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);
    /** A bound on the request body before deduplication. */
    static final int MAX_RAW_STORE_IDS = 1000;

    private final MerchantMemberRepository members;
    private final MerchantInvitationRepository invitations;
    private final InvitationCodeGenerator codes;
    private final Clock clock;

    @Override
    @Transactional(timeout = 10)
    public CreatedInvitationDto create(CreateInvitationCmd cmd) {
        MemberRole role = role(cmd.role());
        Set<StoreId> stores = stores(cmd.storeIds());
        try {
            members.applyLockTimeout(LOCK_TIMEOUT);
            MerchantMember actor = MerchantAccessPolicy.requireActive(members.findActive(cmd.merchantId(), cmd.actor()));
            MerchantMember locked = MerchantAccessPolicy.requireActive(members.lockShared(actor.getId(),
                    cmd.merchantId()));
            MerchantAccessPolicy.checkCreate(locked, role, stores);
            if (locked.getRole() == MemberRole.OWNER && !stores.isEmpty()
                    && members.countStores(cmd.merchantId(), stores) != stores.size()) {
                throw new MemberAccessNotFoundException(Constants.ERROR_MSG_STORE_NOT_FOUND);
            }
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            MerchantInvitation invitation = MerchantInvitation.create(cmd.merchantId(), role, stores, locked.getId(), now);
            InvitationCode code = codes.next();
            invitations.insert(invitation, code.hash());
            log.info("Invitation created: invitationId={} merchantId={} creatorMemberId={} role={} stores={}",
                    invitation.getId(), cmd.merchantId().getValue(), locked.getId().getValue(), role, stores.size());
            return new CreatedInvitationDto(invitation.getId(), code.reveal(), invitation.getExpiresAt());
        } catch (RuntimeException e) {
            throw MemberDbFailures.translate(e);
        }
    }

    private static MemberRole role(String value) {
        MemberRole role;
        try {
            role = value == null ? null : MemberRole.valueOf(value);
        } catch (IllegalArgumentException e) {
            role = null;
        }
        if (role == null) {
            throw new ValidationException("role must be MANAGER or STAFF");
        }
        return MerchantInvitation.requireRole(role);
    }

    /** Present, no null entry, deduplicated, at most 100 distinct (D-B4); an empty set is allowed (U11). */
    private static Set<StoreId> stores(List<UUID> ids) {
        if (ids == null) {
            throw new ValidationException("storeIds is required (may be empty)");
        }
        if (ids.size() > MAX_RAW_STORE_IDS) {
            throw new ValidationException("storeIds has more than " + MAX_RAW_STORE_IDS + " entries");
        }
        if (ids.stream().anyMatch(Objects::isNull)) {
            throw new ValidationException("storeIds must not contain empty entries");
        }
        Set<StoreId> stores = new LinkedHashSet<>();
        ids.forEach(id -> stores.add(StoreId.of(id)));
        if (stores.size() > MerchantInvitation.MAX_STORES) {
            throw new ValidationException("An invitation names at most " + MerchantInvitation.MAX_STORES + " stores");
        }
        return stores;
    }
}
