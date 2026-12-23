package com.dotran.oms.store.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.model.MerchantMember;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Merchant members (ADR 0008). Every query is scoped by the merchant, or by the user for "my memberships" (system rule
 * 4). The write methods need the caller's transaction; locks are held until it ends.
 */
public interface MerchantMemberRepository {

    /** {@code lock_timeout} for the rest of the transaction (member writes use 2 s). */
    void applyLockTimeout(Duration timeout);

    /**
     * Locks the merchant row {@code FOR NO KEY UPDATE} (serialises OWNER assignments and transfers without blocking the
     * {@code FOR KEY SHARE} that every member insert takes on it through its foreign key). False when there is no such
     * merchant.
     */
    boolean lockMerchant(MerchantId merchantId);

    /** The id of the merchant's ACTIVE OWNER, if any (read after {@link #lockMerchant}). */
    Optional<MerchantMemberId> findActiveOwnerId(MerchantId merchantId);

    /** The id of this user's row in this merchant, any status (ids never change and rows are never deleted). */
    Optional<MerchantMemberId> findIdByUser(MerchantId merchantId, UserId userId);

    /**
     * Locks one member row {@code FOR SHARE} (the acting member of a write, M5: conflicts with a transfer's or an edit's
     * {@code FOR NO KEY UPDATE}, not with another actor's share) and returns it as locked, with its stores.
     */
    Optional<MerchantMember> lockShared(MerchantMemberId memberId, MerchantId merchantId);

    /**
     * {@link #lockShared} that waits at most {@code timeout} for the row and leaves the transaction's {@code lock_timeout}
     * as it was, so the caller's own statements keep waiting as they did.
     */
    Optional<MerchantMember> lockSharedWithin(MerchantMemberId memberId, MerchantId merchantId, Duration timeout);

    /** How many of {@code storeIds} are stores of this merchant (an empty set is 0, no query). */
    int countStores(MerchantId merchantId, Set<StoreId> storeIds);

    /** Locks one member row {@code FOR NO KEY UPDATE} and returns it as locked; empty when absent. */
    Optional<MerchantMember> lock(MerchantMemberId memberId, MerchantId merchantId);

    /**
     * Inserts a new member (version 0) with one native statement, so a unique violation surfaces here and not at
     * commit. Throws {@code DataIntegrityViolationException} on 23505.
     */
    void insert(MerchantMember member);

    /**
     * Writes role, status, {@code updated_at} and {@code updated_by_user_id} with
     * {@code version = version + 1 WHERE version = expected}. Returns the new version, or empty on a guard miss.
     */
    Optional<Long> update(MerchantMember member, long expectedVersion);

    /** Bumps only {@code version} and {@code updated_at} (republish): returns the new version, or empty on a miss. */
    Optional<Long> bumpVersion(MerchantMemberId memberId, MerchantId merchantId, long expectedVersion);

    /** Inserts the member's {@code merchant_member_stores} rows (none for an empty set: no statement). */
    void insertStores(MerchantMember member);

    /** Deletes the member's {@code merchant_member_stores} rows (a removed or promoted member holds none). */
    void deleteStores(MerchantMemberId memberId, MerchantId merchantId);

    /**
     * The ACTIVE member of this merchant for this user, if any, <b>without its stores</b> (an empty set): enough for its id
     * and role. To decide on a store use {@link #findActiveWithStores} or a locking read.
     */
    Optional<MerchantMember> findActive(MerchantId merchantId, UserId userId);

    /** As {@link #findActive}, with its stores read in the same statement; locks nothing. */
    Optional<MerchantMember> findActiveWithStores(MerchantId merchantId, UserId userId);

    /** This user's ACTIVE memberships with their merchant's name, by merchant id, after {@code afterMerchantId}. */
    List<Membership> pageForUser(UserId userId, UUID afterMerchantId, int limit);

    /** Member ids by id, after {@code afterId}, optionally of one merchant (republish cursor). */
    List<MemberRef> pageIds(MerchantId merchantId, UUID afterId, int limit);

    /**
     * The stores this member may see, by store id after {@code afterStoreId}: every store of the merchant for an ACTIVE
     * OWNER, only its {@code merchant_member_stores} for an ACTIVE MANAGER or STAFF.
     */
    List<StoreSummary> pageStores(MerchantMember member, UUID afterStoreId, int limit);

    /**
     * The ACTIVE members {@code actor} may see (U15, {@link MerchantMember#isListedFor}), by id after {@code afterId}, each
     * with its stores read in the same statement: all for an ACTIVE OWNER; itself and the STAFF whose stores (at least
     * one) it all holds for an ACTIVE MANAGER. Empty when the actor is no longer an ACTIVE OWNER or MANAGER.
     */
    List<MerchantMember> pageMembers(MerchantMember actor, UUID afterId, int limit);

    record StoreSummary(UUID storeId, String code, String name, String status) {
    }

    record Membership(UUID memberId, UUID merchantId, String merchantName, String role) {
    }

    record MemberRef(MerchantMemberId memberId, MerchantId merchantId) {
    }
}
