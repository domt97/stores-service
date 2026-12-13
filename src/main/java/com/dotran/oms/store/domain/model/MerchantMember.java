package com.dotran.oms.store.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A user's membership of one merchant (ADR 0008, BR-MER-07..10). Immutable: every change returns a new value, and the
 * version comes only from the database (the guarded write returns it). The published snapshot follows the contract
 * (`MerchantMemberChanged`): an ACTIVE OWNER covers all stores and lists none; an ACTIVE MANAGER or STAFF lists the
 * stores it holds (at most {@value #MAX_STORES}); a REMOVED member lists none and keeps its last role.
 */
public final class MerchantMember {

    /** BR-MER-10: a MANAGER or STAFF member holds at most this many stores. */
    public static final int MAX_STORES = 100;

    private final MerchantMemberId id;
    private final MerchantId merchantId;
    private final UserId userId;
    private final MemberRole role;
    private final MemberStatus status;
    private final long version;
    private final Set<StoreId> storeIds;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final UserId updatedBy;

    public MerchantMember(MerchantMemberId id, MerchantId merchantId, UserId userId, MemberRole role,
                          MemberStatus status, long version, Set<StoreId> storeIds, Instant createdAt,
                          Instant updatedAt, UserId updatedBy) {
        this.id = Objects.requireNonNull(id, "id");
        this.merchantId = Objects.requireNonNull(merchantId, "merchantId");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.role = Objects.requireNonNull(role, "role");
        this.status = Objects.requireNonNull(status, "status");
        this.version = version;
        this.storeIds = Set.copyOf(Objects.requireNonNull(storeIds, "storeIds"));
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        this.updatedBy = Objects.requireNonNull(updatedBy, "updatedBy");
        if (version < 0) {
            throw new IllegalArgumentException("version must be >= 0");
        }
        if (this.storeIds.size() > MAX_STORES) {
            throw new IllegalArgumentException("a member holds at most " + MAX_STORES + " stores");
        }
        if (!this.storeIds.isEmpty() && (status != MemberStatus.ACTIVE || role == MemberRole.OWNER)) {
            throw new IllegalArgumentException("only an ACTIVE MANAGER or STAFF member holds stores");
        }
    }

    /** The OWNER created at registration or by the platform admin: version 0, all stores (BR-MER-08). */
    public static MerchantMember newOwner(MerchantId merchantId, UserId userId, UserId by, Instant now) {
        return new MerchantMember(MerchantMemberId.generateId(), merchantId, userId, MemberRole.OWNER,
                MemberStatus.ACTIVE, 0, Set.of(), now, now, by);
    }

    /**
     * A user who accepted an invitation (U1 c): an ACTIVE MANAGER or STAFF member, version 0, the invitation's stores.
     */
    public static MerchantMember newMember(MerchantId merchantId, UserId userId, MemberRole role, Set<StoreId> stores,
                                           UserId by, Instant now) {
        requireInvitedRole(role);
        return new MerchantMember(MerchantMemberId.generateId(), merchantId, userId, role, MemberStatus.ACTIVE, 0,
                stores, now, now, by);
    }

    /**
     * A REMOVED member who accepted an invitation comes back (U10: an ex-OWNER may return as MANAGER): same id and
     * {@code createdAt}, ACTIVE, the invitation's role and stores. Only from REMOVED.
     */
    public MerchantMember rejoin(MemberRole newRole, Set<StoreId> stores, UserId by, Instant now) {
        requireInvitedRole(newRole);
        if (status != MemberStatus.REMOVED) {
            throw new IllegalStateException("only a REMOVED member rejoins");
        }
        return new MerchantMember(id, merchantId, userId, newRole, MemberStatus.ACTIVE, version, stores, createdAt, now,
                by);
    }

    private static void requireInvitedRole(MemberRole role) {
        if (role != MemberRole.MANAGER && role != MemberRole.STAFF) {
            throw new IllegalArgumentException("an invitation makes a MANAGER or STAFF member, never an OWNER");
        }
    }

    /** No access at all; the role is kept (the snapshot carries the last role), the stores are dropped (D-A4). */
    public MerchantMember remove(UserId by, Instant now) {
        return new MerchantMember(id, merchantId, userId, role, MemberStatus.REMOVED, version, Set.of(), createdAt, now,
                by);
    }

    /** The new OWNER of a transfer or an assignment: ACTIVE, all stores, its own store list dropped (U10). */
    public MerchantMember promoteToOwner(UserId by, Instant now) {
        return new MerchantMember(id, merchantId, userId, MemberRole.OWNER, MemberStatus.ACTIVE, version, Set.of(),
                createdAt, now, by);
    }

    /** The same member with the version the database wrote. */
    public MerchantMember withVersion(long newVersion) {
        return new MerchantMember(id, merchantId, userId, role, status, newVersion, storeIds, createdAt, updatedAt,
                updatedBy);
    }

    public boolean isActiveOwner() {
        return status == MemberStatus.ACTIVE && role == MemberRole.OWNER;
    }

    /** True when this member holds every one of {@code stores} (the OWNER holds all of its merchant's stores). */
    public boolean holdsAll(Set<StoreId> stores) {
        return isActiveOwner() || storeIds.containsAll(stores);
    }

    public boolean isActive() {
        return status == MemberStatus.ACTIVE;
    }

    /** {@code allStores} of the published snapshot: true exactly for an ACTIVE OWNER. */
    public boolean allStores() {
        return isActiveOwner();
    }

    /** {@code storeIds} of the published snapshot, sorted by id so the payload is stable. */
    public List<StoreId> snapshotStoreIds() {
        return storeIds.stream().sorted(Comparator.comparing(s -> s.getValue().toString())).toList();
    }

    public MerchantMemberId getId() {
        return id;
    }

    public MerchantId getMerchantId() {
        return merchantId;
    }

    public UserId getUserId() {
        return userId;
    }

    public MemberRole getRole() {
        return role;
    }

    public MemberStatus getStatus() {
        return status;
    }

    public long getVersion() {
        return version;
    }

    public Set<StoreId> getStoreIds() {
        return storeIds;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public UserId getUpdatedBy() {
        return updatedBy;
    }
}
