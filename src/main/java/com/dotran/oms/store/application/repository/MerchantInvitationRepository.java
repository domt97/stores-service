package com.dotran.oms.store.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.model.MerchantInvitation;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Merchant invitations (ADR 0008). Every statement is scoped by the merchant (system rule 4). Writes need the caller's
 * transaction; the invitation row lock is taken before any member row (master plan §6 lock order).
 */
public interface MerchantInvitationRepository {

    /** Inserts a PENDING invitation, its code hash and its stores. */
    void insert(MerchantInvitation invitation, byte[] codeHash);

    /**
     * Locks the invitation with this code hash {@code FOR UPDATE} (lookup and lock in one statement) and returns it
     * with its stores. Not scoped by merchant: the code is the capability and its hash is unique; the caller scopes
     * every later statement by the row's merchant.
     */
    Optional<MerchantInvitation> lockByCodeHash(byte[] codeHash);

    /** PENDING and not expired → ACCEPTED by {@code userId}; true when written. */
    boolean accept(UUID invitationId, MerchantId merchantId, String userId, Instant now);

    /** Locks the invitation {@code FOR UPDATE} and returns it as locked; empty when absent in this merchant. */
    Optional<MerchantInvitation> lockById(UUID invitationId, MerchantId merchantId);

    /**
     * PENDING → REVOKED by {@code revokedBy}, guarded by {@code status = 'PENDING'}; true when written.
     */
    boolean revoke(UUID invitationId, MerchantId merchantId, MerchantMemberId revokedBy, Instant now);

    /** Every invitation of the merchant, by id after {@code after} (the OWNER's list), without stores. */
    List<MerchantInvitation> pageForOwner(MerchantId merchantId, UUID after, int limit);

    /**
     * The invitations this MANAGER could create now (U15): STAFF, at least one store, every store held by it; by id
     * after {@code after}, without stores.
     */
    List<MerchantInvitation> pageForManager(MerchantId merchantId, MerchantMemberId manager, UUID after, int limit);

    /** The stores of these invitations of this merchant, by invitation id (an empty collection runs no query). */
    Map<UUID, Set<StoreId>> storesOf(MerchantId merchantId, Collection<UUID> invitationIds);
}
