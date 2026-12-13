package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.application.usecase.member.EditMemberUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Edits a MANAGER or STAFF member (U1 f/g/h/i, U11). Order: the request shape (400) → the actor and both locks
 * ({@link MemberTargetLocks}: 404, 403) → the target as locked, one the actor may handle (404 "Member not found") → what
 * the actor may grant (403, 404 "Store not found") → the same role and stores: 200, nothing written (a retry after a lost
 * answer is harmless) → the client's version (409 {@code MEMBER_CHANGED}) → write the row, its stores and one snapshot.
 * Every decision uses the rows as locked.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class EditMemberService implements EditMemberUseCase {

    /** A bound on the request body before deduplication. */
    static final int MAX_RAW_STORE_IDS = 1000;

    private final MerchantMemberRepository members;
    private final OutboxEventRepository outbox;
    private final OutboxEventHelper events;
    private final Clock clock;

    @Override
    @Transactional(timeout = 10)
    public MemberDto edit(EditMemberCmd cmd) {
        MemberRole role = role(cmd.role());
        Set<StoreId> stores = stores(cmd.storeIds());
        long version = version(cmd.version());
        try {
            MemberTargetLocks.Locked locked = MemberTargetLocks.lock(members, cmd.merchantId(), cmd.actor(),
                    cmd.memberId());
            MerchantMember actor = locked.actor();
            MerchantMember target = MerchantAccessPolicy.requireHandled(actor, locked.target());
            MerchantAccessPolicy.checkGrant(actor, role, stores);
            if (actor.isActiveOwner() && !stores.isEmpty()
                    && members.countStores(cmd.merchantId(), stores) != stores.size()) {
                throw new MemberAccessNotFoundException(Constants.ERROR_MSG_STORE_NOT_FOUND);
            }
            if (target.getRole() == role && target.getStoreIds().equals(stores)) {
                log.info("Member edit repeated: memberId={}, nothing written", target.getId().getValue());
                return dto(target);
            }
            if (target.getVersion() != version) {
                throw MemberConflictException.memberChanged();
            }
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            MerchantMember next = target.edit(role, stores, cmd.actor(), now);
            long written = members.update(next, target.getVersion())
                    .orElseThrow(() -> new IllegalStateException("member version changed under its row lock"));
            members.deleteStores(next.getId(), next.getMerchantId());
            members.insertStores(next);
            MerchantMember saved = next.withVersion(written);
            outbox.save(events.createMerchantMemberChangedOutboxEvent(saved, written));
            log.info("Member edited: merchantId={} memberId={} role={} stores={} version={}",
                    cmd.merchantId().getValue(), saved.getId().getValue(), role, stores.size(), written);
            return dto(saved);
        } catch (RuntimeException e) {
            throw MemberDbFailures.translate(e);
        }
    }

    static MemberDto dto(MerchantMember m) {
        return new MemberDto(m.getId().getValue(), m.getUserId().getValue(), m.getRole().name(),
                m.snapshotStoreIds().stream().map(StoreId::getValue).toList(), m.getStatus().name(), m.getVersion());
    }

    /** MANAGER or STAFF; OWNER only through the admin endpoint (U1 i): 400. */
    private static MemberRole role(String value) {
        MemberRole role;
        try {
            role = value == null ? null : MemberRole.valueOf(value);
        } catch (IllegalArgumentException e) {
            role = null;
        }
        if (role != MemberRole.MANAGER && role != MemberRole.STAFF) {
            throw new ValidationException("role must be MANAGER or STAFF");
        }
        return role;
    }

    /** Present, no null entry, deduplicated, at most 100 distinct (BR-MER-10); an empty set is allowed (U11). */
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
        if (stores.size() > MerchantMember.MAX_STORES) {
            throw new ValidationException("A member holds at most " + MerchantMember.MAX_STORES + " stores");
        }
        return stores;
    }

    private static long version(Long value) {
        if (value == null || value < 0) {
            throw new ValidationException("version is required (the member's version as last read)");
        }
        return value;
    }
}
