package com.dotran.oms.store.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.enums.MemberRole;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * An invitation to join a merchant as MANAGER or STAFF (BR-MER-07/10, U1 c/d/g/j, U3, U11, U13): for a set of stores
 * (possibly empty: no store access), valid {@link #VALID_FOR}, single use, revocable. The code is not part of it; only
 * its hash is stored.
 */
public final class MerchantInvitation {

    public static final Duration VALID_FOR = Duration.ofDays(7);
    public static final int MAX_STORES = MerchantMember.MAX_STORES;

    private final UUID id;
    private final MerchantId merchantId;
    private final MemberRole role;
    private final Set<StoreId> storeIds;
    private final InvitationStatus status;
    private final Instant expiresAt;
    private final MerchantMemberId createdBy;
    private final String acceptedByUserId;
    private final MerchantMemberId revokedBy;
    private final Instant createdAt;
    private final Instant updatedAt;

    public MerchantInvitation(UUID id, MerchantId merchantId, MemberRole role, Set<StoreId> storeIds,
                              InvitationStatus status, Instant expiresAt, MerchantMemberId createdBy,
                              String acceptedByUserId, MerchantMemberId revokedBy, Instant createdAt,
                              Instant updatedAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.merchantId = Objects.requireNonNull(merchantId, "merchantId");
        this.role = requireRole(role);
        this.storeIds = Set.copyOf(Objects.requireNonNull(storeIds, "storeIds"));
        this.status = Objects.requireNonNull(status, "status");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy");
        this.acceptedByUserId = acceptedByUserId;
        this.revokedBy = revokedBy;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (this.storeIds.size() > MAX_STORES) {
            throw new ValidationException("An invitation names at most " + MAX_STORES + " stores");
        }
    }

    /** A new PENDING invitation, valid {@link #VALID_FOR} from {@code now}. Duplicate stores are dropped. */
    public static MerchantInvitation create(MerchantId merchantId, MemberRole role, Set<StoreId> storeIds,
                                            MerchantMemberId createdBy, Instant now) {
        return new MerchantInvitation(UUID.randomUUID(), merchantId, role, storeIds, InvitationStatus.PENDING,
                now.plus(VALID_FOR), createdBy, null, null, now, now);
    }

    /** U1 j: an invitation is for a MANAGER or STAFF, never the OWNER. A request shape rule: 400. */
    public static MemberRole requireRole(MemberRole role) {
        if (role != MemberRole.MANAGER && role != MemberRole.STAFF) {
            throw new ValidationException("An invitation is for a MANAGER or STAFF member");
        }
        return role;
    }

    /**
     * Whether {@code member} could create this invitation now (U1 d/g, U11, U12, U15): an ACTIVE OWNER always; an
     * ACTIVE MANAGER only for a STAFF invitation with at least one store, every one held by it. Used for the invite
     * check, the MANAGER's list filter and revoke right, and the re-check at accept (A2b).
     */
    public boolean couldBeCreatedBy(MerchantMember member) {
        if (!member.isActive() || !member.getMerchantId().equals(merchantId)) {
            return false;
        }
        if (member.getRole() == MemberRole.OWNER) {
            return true;
        }
        return member.getRole() == MemberRole.MANAGER && role == MemberRole.STAFF && !storeIds.isEmpty()
                && member.holdsAll(storeIds);
    }

    /** The same invitation with its stores (pages are read without them, then filled in one query). */
    public MerchantInvitation withStores(Set<StoreId> stores) {
        return new MerchantInvitation(id, merchantId, role, stores, status, expiresAt, createdBy, acceptedByUserId,
                revokedBy, createdAt, updatedAt);
    }

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    /** The status a reader sees: a PENDING invitation past its expiry is EXPIRED. */
    public String visibleStatus(Instant now) {
        return status == InvitationStatus.PENDING && isExpired(now) ? "EXPIRED" : status.name();
    }

    public List<StoreId> sortedStoreIds() {
        return storeIds.stream().sorted(Comparator.comparing(s -> s.getValue().toString())).toList();
    }

    public UUID getId() {
        return id;
    }

    public MerchantId getMerchantId() {
        return merchantId;
    }

    public MemberRole getRole() {
        return role;
    }

    public Set<StoreId> getStoreIds() {
        return storeIds;
    }

    public InvitationStatus getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public MerchantMemberId getCreatedBy() {
        return createdBy;
    }

    public String getAcceptedByUserId() {
        return acceptedByUserId;
    }

    public MerchantMemberId getRevokedBy() {
        return revokedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
