package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Who may use the seller endpoints of a merchant and its stores (ADR 0008, BR-USR-03, BR-USR-06). Every use case calls it
 * <b>first</b>, before any other lookup, so a refusal never says what exists. Answers, in this order: not an ACTIVE member
 * → 404 "Merchant not found"; a store the member does not hold → 404 "Store not found"; a role the action does not list →
 * 403.
 * <p>
 * An OWNER holds every store <b>of its merchant</b> and {@link MerchantMember#holdsAll} does not know which those are: the
 * use case still checks that the store belongs to the merchant (404).
 * <p>
 * Writes use the {@code lock…} methods, inside their transaction: the acting member's row is locked {@code FOR SHARE} and
 * the decision is taken on the row as locked (M5), so a removal, an edit or a transfer of that member happens entirely
 * before the write (which is then refused) or after it. The {@code require…} methods lock nothing: reads, and the checks
 * an import makes before its transaction.
 */
@Component
@RequiredArgsConstructor
public class SellerAccessGuard {

    /** How long a write waits for the acting member's row before 503 {@code MEMBER_BUSY}. */
    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);

    private final MerchantMemberRepository members;

    /** Any member of the merchant. */
    public void requireMember(MerchantId merchantId, UserId actor) {
        requireIds(merchantId, actor);
        MerchantAccessPolicy.requireActive(members.findActive(merchantId, actor));
    }

    /** Any member that holds the store. */
    public void requireStoreRead(MerchantId merchantId, StoreId storeId, UserId actor) {
        readHolder(merchantId, storeId, actor);
    }

    /** The OWNER, or a MANAGER that holds the store. Not enough for a write: see {@link #lockStoreEditor}. */
    public void requireStoreEditor(MerchantId merchantId, StoreId storeId, UserId actor) {
        requireEditorRole(readHolder(merchantId, storeId, actor));
    }

    /** As {@link #requireStoreEditor}, on the member's row locked until the transaction ends. */
    public void lockStoreEditor(MerchantId merchantId, StoreId storeId, UserId actor) {
        Objects.requireNonNull(storeId, "storeId");
        MerchantMember locked = lockActive(merchantId, actor);
        requireHolds(locked, storeId);
        requireEditorRole(locked);
    }

    /** The merchant's OWNER, on its row locked until the transaction ends. */
    public void lockOwner(MerchantId merchantId, UserId actor) {
        if (lockActive(merchantId, actor).getRole() != MemberRole.OWNER) {
            throw new ForbiddenException();
        }
    }

    private MerchantMember readHolder(MerchantId merchantId, StoreId storeId, UserId actor) {
        requireIds(merchantId, actor);
        Objects.requireNonNull(storeId, "storeId");
        MerchantMember member = MerchantAccessPolicy.requireActive(members.findActiveWithStores(merchantId, actor));
        requireHolds(member, storeId);
        return member;
    }

    private MerchantMember lockActive(MerchantId merchantId, UserId actor) {
        requireIds(merchantId, actor);
        MerchantMember found = MerchantAccessPolicy.requireActive(members.findActive(merchantId, actor));
        return MerchantAccessPolicy.requireActive(lock(found, merchantId));
    }

    /** Only this call is translated to MEMBER_BUSY: a lock wait of the use case itself is not about the membership. */
    private Optional<MerchantMember> lock(MerchantMember member, MerchantId merchantId) {
        try {
            return members.lockSharedWithin(member.getId(), merchantId, LOCK_TIMEOUT);
        } catch (RuntimeException e) {
            throw MemberDbFailures.translate(e);
        }
    }

    private static void requireHolds(MerchantMember member, StoreId storeId) {
        if (!member.holdsAll(Set.of(storeId))) {
            throw new MemberAccessNotFoundException(Constants.ERROR_MSG_STORE_NOT_FOUND);
        }
    }

    private static void requireEditorRole(MerchantMember member) {
        if (member.getRole() == MemberRole.STAFF) {
            throw new ForbiddenException();
        }
    }

    /** A missing actor is a wiring mistake (a command built without it), never an anonymous caller to let through. */
    private static void requireIds(MerchantId merchantId, UserId actor) {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(actor, "actor");
    }
}
