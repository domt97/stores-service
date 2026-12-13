package com.dotran.oms.store.invitation;

import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V13 by constraint name: role, status, code hash, expiry, the accepted/revoked pairings, the composite keys. */
@DisplayName("V13 merchant_invitations SQL")
class InvitationSqlIT extends PostgresIT {

    private static final String INSERT = "INSERT INTO merchant_invitations (id, merchant_id, role, code_hash, status, "
            + "expires_at, created_by_member_id, accepted_by_user_id, revoked_by_member_id, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, now() + interval '7 days', ?, ?, ?, now(), now())";

    private UUID invitation(UUID m, UUID creator, String role, byte[] hash, String status, String acceptedBy,
                            UUID revokedBy) {
        UUID id = UUID.randomUUID();
        jdbc.update(INSERT, id, m, role, hash, status, creator, acceptedBy, revokedBy);
        return id;
    }

    private static byte[] hash(int seed) {
        byte[] h = new byte[32];
        h[0] = (byte) seed;
        h[1] = (byte) (seed >> 8);
        return h;
    }

    private void refused(Runnable write, String constraint) {
        assertThatThrownBy(write::run).as(constraint).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining(constraint);
    }

    @Test
    @DisplayName("CHECKs: role (never OWNER), status, 32-byte hash, expiry after creation, accepted and revoked pairings")
    void checks() {
        UUID m = insertMerchant("PHO");
        UUID lan = insertMember(m, "lan", "OWNER", "ACTIVE", 0);
        refused(() -> invitation(m, lan, "OWNER", hash(1), "PENDING", null, null), "ck_merchant_invitations_role");
        refused(() -> invitation(m, lan, "STAFF", hash(2), "GONE", null, null), "ck_merchant_invitations_status");
        refused(() -> invitation(m, lan, "STAFF", new byte[31], "PENDING", null, null), "ck_merchant_invitations_code_hash");
        refused(() -> invitation(m, lan, "STAFF", hash(3), "ACCEPTED", null, null), "ck_merchant_invitations_accepted");
        refused(() -> invitation(m, lan, "STAFF", hash(4), "PENDING", "kc-hoa", null), "ck_merchant_invitations_accepted");
        refused(() -> invitation(m, lan, "STAFF", hash(5), "REVOKED", null, null), "ck_merchant_invitations_revoked");
        refused(() -> invitation(m, lan, "STAFF", hash(6), "PENDING", null, lan), "ck_merchant_invitations_revoked");
        refused(() -> jdbc.update("INSERT INTO merchant_invitations (id, merchant_id, role, code_hash, status, expires_at, "
                + "created_by_member_id, created_at, updated_at) VALUES (?, ?, 'STAFF', ?, 'PENDING', now(), ?, now(), now())",
                UUID.randomUUID(), m, hash(7), lan), "ck_merchant_invitations_expiry");
        invitation(m, lan, "STAFF", hash(8), "ACCEPTED", "kc-hoa", null);
        invitation(m, lan, "MANAGER", hash(9), "REVOKED", null, lan);
        invitation(m, lan, "STAFF", hash(10), "PENDING", null, null);
        refused(() -> invitation(m, lan, "STAFF", hash(10), "PENDING", null, null), "uk_merchant_invitations_code_hash");
    }

    @Test
    @DisplayName("composite keys: creator, revoker and stores must belong to the invitation's merchant")
    void compositeKeys() {
        UUID pho = insertMerchant("PHO");
        UUID bun = insertMerchant("BUN");
        UUID lan = insertMember(pho, "lan", "OWNER", "ACTIVE", 0);
        UUID bunOwner = insertMember(bun, "minh", "OWNER", "ACTIVE", 0);
        refused(() -> invitation(pho, bunOwner, "STAFF", hash(1), "PENDING", null, null),
                "fk_merchant_invitations_creator");
        refused(() -> invitation(pho, lan, "STAFF", hash(2), "REVOKED", null, bunOwner),
                "fk_merchant_invitations_revoker");
        UUID inv = invitation(pho, lan, "STAFF", hash(3), "PENDING", null, null);
        UUID q1 = insertStore(pho, "Q1");
        UUID b1 = insertStore(bun, "B1");
        String store = "INSERT INTO merchant_invitation_stores (invitation_id, store_id, merchant_id) VALUES (?, ?, ?)";
        assertThat(jdbc.update(store, inv, q1, pho)).isEqualTo(1);
        refused(() -> jdbc.update(store, inv, b1, pho), "fk_merchant_invitation_stores_store");
        refused(() -> jdbc.update(store, inv, b1, bun), "fk_merchant_invitation_stores_invitation");
        refused(() -> jdbc.update(store, inv, q1, pho), "pk_merchant_invitation_stores");
    }
}
