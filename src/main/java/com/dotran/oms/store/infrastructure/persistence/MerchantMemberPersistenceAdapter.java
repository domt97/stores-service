package com.dotran.oms.store.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * {@code merchant_members} and {@code merchant_member_stores} with plain JDBC (ADR 0008). Every statement carries the
 * merchant (or, for "my memberships", the user): system rule 4. Writes need the caller's transaction (MANDATORY); row
 * locks are held until it ends. Lock modes: the merchant row and the member rows {@code FOR NO KEY UPDATE}, which still
 * lets other transactions insert members (their foreign key takes {@code FOR KEY SHARE}) and still conflicts with an
 * acting member's {@code FOR SHARE}.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class MerchantMemberPersistenceAdapter implements MerchantMemberRepository {

    private static final String COLUMNS =
            "id, merchant_id, user_id, role, status, version, created_at, updated_at, updated_by_user_id";

    private static final String LOCK_MERCHANT = "SELECT id FROM merchants WHERE id = :merchantId FOR NO KEY UPDATE";
    private static final String ACTIVE_OWNER_ID = """
            SELECT id FROM merchant_members
            WHERE merchant_id = :merchantId AND role = 'OWNER' AND status = 'ACTIVE'
            """;
    private static final String ID_BY_USER =
            "SELECT id FROM merchant_members WHERE merchant_id = :merchantId AND user_id = :userId";
    private static final String LOCK_MEMBER = "SELECT " + COLUMNS + " FROM merchant_members "
            + "WHERE id = :id AND merchant_id = :merchantId FOR NO KEY UPDATE";
    private static final String LOCK_MEMBER_SHARED = "SELECT " + COLUMNS + " FROM merchant_members "
            + "WHERE id = :id AND merchant_id = :merchantId FOR SHARE";
    private static final String COUNT_STORES = "SELECT count(*) FROM stores WHERE merchant_id = :merchantId "
            + "AND id = ANY(CAST(:ids AS uuid[]))";
    private static final String STORES_OF =
            "SELECT store_id FROM merchant_member_stores WHERE member_id = :id AND merchant_id = :merchantId";
    private static final String INSERT = """
            INSERT INTO merchant_members (id, merchant_id, user_id, role, status, version, created_at, updated_at,
                                          updated_by_user_id)
            VALUES (:id, :merchantId, :userId, :role, :status, 0, :createdAt, :updatedAt, :updatedBy)
            """;
    private static final String UPDATE = """
            UPDATE merchant_members
            SET role = :role, status = :status, updated_at = :updatedAt, updated_by_user_id = :updatedBy,
                version = version + 1
            WHERE id = :id AND merchant_id = :merchantId AND version = :version
            RETURNING version
            """;
    private static final String BUMP = """
            UPDATE merchant_members SET version = version + 1, updated_at = now()
            WHERE id = :id AND merchant_id = :merchantId AND version = :version
            RETURNING version
            """;
    private static final String INSERT_STORES = """
            INSERT INTO merchant_member_stores (member_id, store_id, merchant_id)
            SELECT :id, s, :merchantId FROM unnest(CAST(:storeIds AS uuid[])) AS s
            """;
    private static final String DELETE_STORES =
            "DELETE FROM merchant_member_stores WHERE member_id = :id AND merchant_id = :merchantId";
    private static final String ACTIVE_BY_USER = "SELECT " + COLUMNS + " FROM merchant_members "
            + "WHERE merchant_id = :merchantId AND user_id = :userId AND status = 'ACTIVE'";
    private static final String ACTIVE_BY_USER_WITH_STORES = """
            SELECT mm.id, mm.merchant_id, mm.user_id, mm.role, mm.status, mm.version, mm.created_at, mm.updated_at,
                   mm.updated_by_user_id,
                   ARRAY(SELECT ms.store_id FROM merchant_member_stores ms
                         WHERE ms.merchant_id = :merchantId AND ms.member_id = mm.id) AS store_ids
            FROM merchant_members mm
            WHERE mm.merchant_id = :merchantId AND mm.user_id = :userId AND mm.status = 'ACTIVE'
            """;
    private static final String PAGE_FOR_USER = """
            SELECT mm.id, mm.merchant_id, m.name, mm.role
            FROM merchant_members mm JOIN merchants m ON m.id = mm.merchant_id
            WHERE mm.user_id = :userId AND mm.status = 'ACTIVE'
              AND (CAST(:after AS uuid) IS NULL OR mm.merchant_id > CAST(:after AS uuid))
            ORDER BY mm.merchant_id
            LIMIT :limit
            """;
    private static final String PAGE_IDS = """
            SELECT id, merchant_id FROM merchant_members
            WHERE (CAST(:merchantId AS uuid) IS NULL OR merchant_id = CAST(:merchantId AS uuid))
              AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid))
            ORDER BY id
            LIMIT :limit
            """;
    private static final String PAGE_ALL_STORES = """
            SELECT id, code, name, status FROM stores
            WHERE merchant_id = :merchantId AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid))
            ORDER BY id
            LIMIT :limit
            """;
    private static final String PAGE_MEMBER_STORES = """
            SELECT s.id, s.code, s.name, s.status
            FROM merchant_member_stores ms JOIN stores s ON s.id = ms.store_id AND s.merchant_id = ms.merchant_id
            WHERE ms.member_id = :memberId AND ms.merchant_id = :merchantId
              AND (CAST(:after AS uuid) IS NULL OR s.id > CAST(:after AS uuid))
            ORDER BY s.id
            LIMIT :limit
            """;

    private static final String MEMBER_PAGE_SELECT = """
            SELECT mm.id, mm.merchant_id, mm.user_id, mm.role, mm.status, mm.version, mm.created_at, mm.updated_at,
                   mm.updated_by_user_id,
                   ARRAY(SELECT ms.store_id FROM merchant_member_stores ms
                         WHERE ms.merchant_id = :merchantId AND ms.member_id = mm.id
                         ORDER BY CAST(ms.store_id AS text)) AS store_ids
            FROM merchant_members mm
            WHERE mm.merchant_id = :merchantId AND mm.status = 'ACTIVE'
              AND (CAST(:after AS uuid) IS NULL OR mm.id > CAST(:after AS uuid))
            """;
    /** Public for the query-plan test (MemberListIT): EXPLAIN runs on this exact text. */
    public static final String PAGE_MEMBERS_OWNER = MEMBER_PAGE_SELECT + """
              AND EXISTS (SELECT 1 FROM merchant_members a
                          WHERE a.id = :self AND a.merchant_id = :merchantId AND a.status = 'ACTIVE'
                            AND a.role = 'OWNER')
            ORDER BY mm.id
            LIMIT :limit
            """;
    /**
     * Itself, and the STAFF with at least one store, every one held by the MANAGER (the SQL of
     * {@code MerchantMember.canBeHandledBy}). Public for the query-plan test (MemberListIT).
     */
    public static final String PAGE_MEMBERS_MANAGER = MEMBER_PAGE_SELECT + """
              AND EXISTS (SELECT 1 FROM merchant_members a
                          WHERE a.id = :self AND a.merchant_id = :merchantId AND a.status = 'ACTIVE'
                            AND a.role = 'MANAGER')
              AND (mm.id = :self
                   OR (mm.role = 'STAFF'
                       AND EXISTS (SELECT 1 FROM merchant_member_stores s
                                   WHERE s.merchant_id = :merchantId AND s.member_id = mm.id)
                       AND NOT EXISTS (SELECT 1 FROM merchant_member_stores s
                                       WHERE s.merchant_id = :merchantId AND s.member_id = mm.id
                                         AND NOT EXISTS (SELECT 1 FROM merchant_member_stores h
                                                         WHERE h.merchant_id = :merchantId AND h.member_id = :self
                                                           AND h.store_id = s.store_id))))
            ORDER BY mm.id
            LIMIT :limit
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void applyLockTimeout(Duration timeout) {
        setLockTimeout(timeout.toMillis() + "ms");
    }

    private void setLockTimeout(String value) {
        jdbc.getJdbcTemplate().queryForList("SELECT set_config('lock_timeout', ?, true)", value);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockMerchant(MerchantId merchantId) {
        return !jdbc.queryForList(LOCK_MERCHANT, merchant(merchantId), UUID.class).isEmpty();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantMemberId> findActiveOwnerId(MerchantId merchantId) {
        return jdbc.queryForList(ACTIVE_OWNER_ID, merchant(merchantId), UUID.class).stream()
                .findFirst().map(MerchantMemberId::of);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantMemberId> findIdByUser(MerchantId merchantId, UserId userId) {
        return jdbc.queryForList(ID_BY_USER, merchant(merchantId).addValue("userId", userId.getValue()), UUID.class)
                .stream().findFirst().map(MerchantMemberId::of);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantMember> lock(MerchantMemberId memberId, MerchantId merchantId) {
        return lockWith(LOCK_MEMBER, memberId, merchantId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantMember> lockShared(MerchantMemberId memberId, MerchantId merchantId) {
        return lockWith(LOCK_MEMBER_SHARED, memberId, merchantId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantMember> lockSharedWithin(MerchantMemberId memberId, MerchantId merchantId, Duration timeout) {
        String previous = jdbc.getJdbcTemplate().queryForObject("SELECT current_setting('lock_timeout')", String.class);
        applyLockTimeout(timeout);
        // No finally: when the lock fails the transaction is aborted, and the rollback drops the setting.
        Optional<MerchantMember> locked = lockWith(LOCK_MEMBER_SHARED, memberId, merchantId);
        setLockTimeout(previous);
        return locked;
    }

    @Override
    public int countStores(MerchantId merchantId, Set<StoreId> storeIds) {
        if (storeIds.isEmpty()) {
            return 0;
        }
        Integer n = jdbc.queryForObject(COUNT_STORES, merchant(merchantId).addValue("ids",
                "{" + String.join(",", storeIds.stream().map(s -> s.getValue().toString()).toList()) + "}"),
                Integer.class);
        return n == null ? 0 : n;
    }

    /** The row locked by {@code sql}, with its stores read under the lock (every writer of them locks the row first). */
    private Optional<MerchantMember> lockWith(String sql, MerchantMemberId memberId, MerchantId merchantId) {
        MapSqlParameterSource params = merchant(merchantId).addValue("id", memberId.getValue());
        List<MerchantMember> rows = jdbc.query(sql, params, (rs, n) -> row(rs, Set.of()));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        MerchantMember locked = rows.get(0);
        Set<StoreId> stores = new HashSet<>(jdbc.queryForList(STORES_OF, params, UUID.class).stream()
                .map(StoreId::of).toList());
        return Optional.of(stores.isEmpty() ? locked : withStores(locked, stores));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(MerchantMember member) {
        jdbc.update(INSERT, merchant(member.getMerchantId())
                .addValue("id", member.getId().getValue())
                .addValue("userId", member.getUserId().getValue())
                .addValue("role", member.getRole().name())
                .addValue("status", member.getStatus().name())
                .addValue("createdAt", Timestamp.from(member.getCreatedAt()))
                .addValue("updatedAt", Timestamp.from(member.getUpdatedAt()))
                .addValue("updatedBy", member.getUpdatedBy().getValue()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> update(MerchantMember member, long expectedVersion) {
        return jdbc.queryForList(UPDATE, merchant(member.getMerchantId())
                        .addValue("id", member.getId().getValue())
                        .addValue("role", member.getRole().name())
                        .addValue("status", member.getStatus().name())
                        .addValue("updatedAt", Timestamp.from(member.getUpdatedAt()))
                        .addValue("updatedBy", member.getUpdatedBy().getValue())
                        .addValue("version", expectedVersion), Long.class)
                .stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> bumpVersion(MerchantMemberId memberId, MerchantId merchantId, long expectedVersion) {
        return jdbc.queryForList(BUMP, merchant(merchantId).addValue("id", memberId.getValue())
                .addValue("version", expectedVersion), Long.class).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insertStores(MerchantMember member) {
        if (member.getStoreIds().isEmpty()) {
            return;
        }
        jdbc.update(INSERT_STORES, merchant(member.getMerchantId()).addValue("id", member.getId().getValue())
                .addValue("storeIds", "{" + String.join(",", member.getStoreIds().stream()
                        .map(s -> s.getValue().toString()).toList()) + "}"));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteStores(MerchantMemberId memberId, MerchantId merchantId) {
        jdbc.update(DELETE_STORES, merchant(merchantId).addValue("id", memberId.getValue()));
    }

    @Override
    public Optional<MerchantMember> findActive(MerchantId merchantId, UserId userId) {
        return jdbc.query(ACTIVE_BY_USER, merchant(merchantId).addValue("userId", userId.getValue()),
                (rs, n) -> row(rs, Set.of())).stream().findFirst();
    }

    @Override
    public Optional<MerchantMember> findActiveWithStores(MerchantId merchantId, UserId userId) {
        return jdbc.query(ACTIVE_BY_USER_WITH_STORES, merchant(merchantId).addValue("userId", userId.getValue()),
                (rs, n) -> row(rs, storeIds(rs.getArray("store_ids")))).stream().findFirst();
    }

    @Override
    public List<Membership> pageForUser(UserId userId, UUID afterMerchantId, int limit) {
        return jdbc.query(PAGE_FOR_USER, new MapSqlParameterSource()
                        .addValue("userId", userId.getValue())
                        .addValue("after", afterMerchantId)
                        .addValue("limit", limit),
                (rs, n) -> new Membership(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4)));
    }

    @Override
    public List<MemberRef> pageIds(MerchantId merchantId, UUID afterId, int limit) {
        return jdbc.query(PAGE_IDS, new MapSqlParameterSource()
                        .addValue("merchantId", merchantId == null ? null : merchantId.getValue())
                        .addValue("after", afterId)
                        .addValue("limit", limit),
                (rs, n) -> new MemberRef(MerchantMemberId.of(rs.getObject(1, UUID.class)),
                        MerchantId.of(rs.getObject(2, UUID.class))));
    }

    @Override
    public List<StoreSummary> pageStores(MerchantMember member, UUID afterStoreId, int limit) {
        MapSqlParameterSource params = merchant(member.getMerchantId())
                .addValue("memberId", member.getId().getValue())
                .addValue("after", afterStoreId)
                .addValue("limit", limit);
        String sql = member.allStores() ? PAGE_ALL_STORES : PAGE_MEMBER_STORES;
        return jdbc.query(sql, params, (rs, n) -> new StoreSummary(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getString(3), rs.getString(4)));
    }

    @Override
    public List<MerchantMember> pageMembers(MerchantMember actor, UUID afterId, int limit) {
        if (!actor.isActive() || actor.getRole() == MemberRole.STAFF) {
            return List.of();
        }
        String sql = actor.getRole() == MemberRole.OWNER ? PAGE_MEMBERS_OWNER : PAGE_MEMBERS_MANAGER;
        return jdbc.query(sql, merchant(actor.getMerchantId())
                        .addValue("self", actor.getId().getValue())
                        .addValue("after", afterId)
                        .addValue("limit", limit),
                (rs, n) -> row(rs, storeIds(rs.getArray("store_ids"))));
    }

    private static Set<StoreId> storeIds(java.sql.Array array) throws SQLException {
        Set<StoreId> stores = new HashSet<>();
        for (Object id : (Object[]) array.getArray()) {
            stores.add(StoreId.of((UUID) id));
        }
        return stores;
    }

    private static MapSqlParameterSource merchant(MerchantId merchantId) {
        return new MapSqlParameterSource().addValue("merchantId", merchantId.getValue());
    }

    private static MerchantMember row(ResultSet rs, Set<StoreId> stores) throws SQLException {
        return new MerchantMember(MerchantMemberId.of(rs.getObject("id", UUID.class)),
                MerchantId.of(rs.getObject("merchant_id", UUID.class)), UserId.of(rs.getString("user_id")),
                MemberRole.valueOf(rs.getString("role")), MemberStatus.valueOf(rs.getString("status")),
                rs.getLong("version"), stores, instant(rs, "created_at"), instant(rs, "updated_at"),
                UserId.of(rs.getString("updated_by_user_id")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }

    private static MerchantMember withStores(MerchantMember m, Set<StoreId> stores) {
        return new MerchantMember(m.getId(), m.getMerchantId(), m.getUserId(), m.getRole(), m.getStatus(),
                m.getVersion(), stores, m.getCreatedAt(), m.getUpdatedAt(), m.getUpdatedBy());
    }
}
