package com.dotran.oms.store.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.InvitationStatus;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.model.MerchantInvitation;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * {@code merchant_invitations} and {@code merchant_invitation_stores} with plain JDBC. Every statement carries the
 * merchant. The code hash is written once and never read back into the domain.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class MerchantInvitationPersistenceAdapter implements MerchantInvitationRepository {

    private static final String COLUMNS = "id, merchant_id, role, status, expires_at, created_by_member_id, "
            + "accepted_by_user_id, revoked_by_member_id, created_at, updated_at";
    private static final String INSERT = """
            INSERT INTO merchant_invitations (id, merchant_id, role, code_hash, status, expires_at, created_by_member_id,
                                              created_at, updated_at)
            VALUES (:id, :merchantId, :role, :codeHash, 'PENDING', :expiresAt, :createdBy, :createdAt, :createdAt)
            """;
    private static final String INSERT_STORES = """
            INSERT INTO merchant_invitation_stores (invitation_id, store_id, merchant_id)
            SELECT :id, s, :merchantId FROM unnest(CAST(:storeIds AS uuid[])) AS s
            """;
    private static final String LOCK = "SELECT " + COLUMNS + " FROM merchant_invitations "
            + "WHERE id = :id AND merchant_id = :merchantId FOR UPDATE";
    private static final String LOCK_BY_CODE = "SELECT " + COLUMNS + " FROM merchant_invitations "
            + "WHERE code_hash = :codeHash FOR UPDATE";
    private static final String ACCEPT = """
            UPDATE merchant_invitations SET status = 'ACCEPTED', accepted_by_user_id = :userId, updated_at = :now
            WHERE id = :id AND merchant_id = :merchantId AND status = 'PENDING' AND expires_at > :now
            """;
    private static final String REVOKE = """
            UPDATE merchant_invitations SET status = 'REVOKED', revoked_by_member_id = :revokedBy, updated_at = :now
            WHERE id = :id AND merchant_id = :merchantId AND status = 'PENDING'
            """;
    private static final String PAGE_OWNER = "SELECT " + COLUMNS + " FROM merchant_invitations "
            + "WHERE merchant_id = :merchantId AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid)) "
            + "ORDER BY id LIMIT :limit";
    /** Public for the query-plan test (InvitationListIT): EXPLAIN runs on this exact text. */
    public static final String PAGE_MANAGER = """
            SELECT i.id, i.merchant_id, i.role, i.status, i.expires_at, i.created_by_member_id, i.accepted_by_user_id,
                   i.revoked_by_member_id, i.created_at, i.updated_at
            FROM merchant_invitations i
            WHERE i.merchant_id = :merchantId AND i.role = 'STAFF'
              AND (CAST(:after AS uuid) IS NULL OR i.id > CAST(:after AS uuid))
              AND EXISTS (SELECT 1 FROM merchant_invitation_stores s
                          WHERE s.merchant_id = :merchantId AND s.invitation_id = i.id)
              AND NOT EXISTS (SELECT 1 FROM merchant_invitation_stores s
                              WHERE s.merchant_id = :merchantId AND s.invitation_id = i.id
                                AND NOT EXISTS (SELECT 1 FROM merchant_member_stores ms
                                                WHERE ms.merchant_id = :merchantId AND ms.member_id = :manager
                                                  AND ms.store_id = s.store_id))
            ORDER BY i.id
            LIMIT :limit
            """;
    private static final String STORES_OF = """
            SELECT invitation_id, store_id FROM merchant_invitation_stores
            WHERE merchant_id = :merchantId AND invitation_id = ANY(CAST(:ids AS uuid[]))
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(MerchantInvitation invitation, byte[] codeHash) {
        MapSqlParameterSource params = merchant(invitation.getMerchantId())
                .addValue("id", invitation.getId())
                .addValue("role", invitation.getRole().name())
                .addValue("codeHash", codeHash)
                .addValue("expiresAt", Timestamp.from(invitation.getExpiresAt()))
                .addValue("createdBy", invitation.getCreatedBy().getValue())
                .addValue("createdAt", Timestamp.from(invitation.getCreatedAt()));
        jdbc.update(INSERT, params);
        if (!invitation.getStoreIds().isEmpty()) {
            jdbc.update(INSERT_STORES, params.addValue("storeIds",
                    uuidArray(invitation.getStoreIds().stream().map(StoreId::getValue).toList())));
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantInvitation> lockById(UUID invitationId, MerchantId merchantId) {
        List<MerchantInvitation> rows = jdbc.query(LOCK, merchant(merchantId).addValue("id", invitationId),
                (rs, n) -> row(rs, Set.of()));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Set<StoreId> stores = storesOf(merchantId, List.of(invitationId)).getOrDefault(invitationId, Set.of());
        return Optional.of(rows.get(0).withStores(stores));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<MerchantInvitation> lockByCodeHash(byte[] codeHash) {
        List<MerchantInvitation> rows = jdbc.query(LOCK_BY_CODE, new MapSqlParameterSource("codeHash", codeHash),
                (rs, n) -> row(rs, Set.of()));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        MerchantInvitation locked = rows.get(0);
        return Optional.of(locked.withStores(storesOf(locked.getMerchantId(), List.of(locked.getId()))
                .getOrDefault(locked.getId(), Set.of())));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean accept(UUID invitationId, MerchantId merchantId, String userId, Instant now) {
        return jdbc.update(ACCEPT, merchant(merchantId).addValue("id", invitationId).addValue("userId", userId)
                .addValue("now", Timestamp.from(now))) == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean revoke(UUID invitationId, MerchantId merchantId, MerchantMemberId revokedBy, Instant now) {
        return jdbc.update(REVOKE, merchant(merchantId).addValue("id", invitationId)
                .addValue("revokedBy", revokedBy.getValue()).addValue("now", Timestamp.from(now))) == 1;
    }

    @Override
    public List<MerchantInvitation> pageForOwner(MerchantId merchantId, UUID after, int limit) {
        return jdbc.query(PAGE_OWNER, merchant(merchantId).addValue("after", after).addValue("limit", limit),
                (rs, n) -> row(rs, Set.of()));
    }

    @Override
    public List<MerchantInvitation> pageForManager(MerchantId merchantId, MerchantMemberId manager, UUID after,
                                                   int limit) {
        return jdbc.query(PAGE_MANAGER, merchant(merchantId).addValue("manager", manager.getValue())
                .addValue("after", after).addValue("limit", limit), (rs, n) -> row(rs, Set.of()));
    }

    @Override
    public Map<UUID, Set<StoreId>> storesOf(MerchantId merchantId, Collection<UUID> invitationIds) {
        Map<UUID, Set<StoreId>> stores = new HashMap<>();
        if (invitationIds.isEmpty()) {
            return stores;
        }
        jdbc.query(STORES_OF, merchant(merchantId).addValue("ids", uuidArray(invitationIds)), rs -> {
            stores.computeIfAbsent(rs.getObject("invitation_id", UUID.class), k -> new HashSet<>())
                    .add(StoreId.of(rs.getObject("store_id", UUID.class)));
        });
        return stores;
    }

    private static MapSqlParameterSource merchant(MerchantId merchantId) {
        return new MapSqlParameterSource().addValue("merchantId", merchantId.getValue());
    }

    private static String uuidArray(Collection<UUID> ids) {
        return "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}";
    }

    private static MerchantInvitation row(ResultSet rs, Set<StoreId> stores) throws SQLException {
        UUID revoker = rs.getObject("revoked_by_member_id", UUID.class);
        return new MerchantInvitation(rs.getObject("id", UUID.class),
                MerchantId.of(rs.getObject("merchant_id", UUID.class)), MemberRole.valueOf(rs.getString("role")),
                stores, InvitationStatus.valueOf(rs.getString("status")), instant(rs, "expires_at"),
                MerchantMemberId.of(rs.getObject("created_by_member_id", UUID.class)),
                rs.getString("accepted_by_user_id"), revoker == null ? null : MerchantMemberId.of(revoker),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }
}
