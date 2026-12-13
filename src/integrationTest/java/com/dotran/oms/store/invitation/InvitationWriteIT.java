package com.dotran.oms.store.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.CreatedInvitationDto;
import com.dotran.oms.store.application.service.invitation.CreateInvitationService;
import com.dotran.oms.store.application.service.invitation.RevokeInvitationService;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.valueobject.InvitationCode;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Create and revoke against Postgres: what is written, what is refused (nothing written), and never an event. */
@DisplayName("Invitation create and revoke")
class InvitationWriteIT extends PostgresIT {

    @Autowired private CreateInvitationService create;
    @Autowired private RevokeInvitationService revoke;
    private WalSlot wal;
    private UUID m;
    private UUID lan;
    private UUID minh;
    private UUID q1;
    private UUID q2;

    @BeforeEach
    void setUp() {
        wal = WalSlot.create(jdbc, "invitation_write_it");
        m = insertMerchant("PHO");
        lan = insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        minh = insertMember(m, "kc-minh", "MANAGER", "ACTIVE", 0);
        insertMember(m, "kc-hoa", "STAFF", "ACTIVE", 0);
        insertMember(m, "kc-old", "STAFF", "REMOVED", 1);
        q1 = insertStore(m, "Q1");
        q2 = insertStore(m, "Q2");
        grantStore(minh, m, q1);
        wal.changes();
    }

    @AfterEach
    void tearDown() {
        wal.drop();
    }

    private CreatedInvitationDto invite(String user, String role, List<UUID> stores) {
        return create.create(new CreateInvitationCmd(MerchantId.of(m), role, stores, UserId.of(user)));
    }

    private int invitations() {
        return count("SELECT count(*) FROM merchant_invitations");
    }

    @Test
    @DisplayName("OWNER: invitation + stores (duplicates once), only the code's hash stored, 7 days, no event")
    void ownerCreates() {
        CreatedInvitationDto dto = invite("kc-lan", "MANAGER", List.of(q1, q2, q1));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM merchant_invitations WHERE id = ?", dto.invitationId());
        assertThat(row).containsEntry("role", "MANAGER").containsEntry("status", "PENDING")
                .containsEntry("created_by_member_id", lan);
        assertThat((byte[]) row.get("code_hash")).isEqualTo(InvitationCode.parse(dto.code()).hash());
        assertThat(jdbc.queryForObject("SELECT expires_at - created_at = interval '7 days' FROM merchant_invitations",
                Boolean.class)).isTrue();
        assertThat(count("SELECT count(*) FROM merchant_invitation_stores WHERE invitation_id = ?", dto.invitationId()))
                .isEqualTo(2);
        assertThat(wal.changes().stream().filter(WalSlot.Change::isOutbox)).isEmpty();
    }

    @Test
    @DisplayName("refusals write nothing: MANAGER for a store not held (404), MANAGER role (403), STAFF (403), REMOVED and stranger (404), other merchant's store (404)")
    void refusals() {
        UUID other = insertStore(insertMerchant("BUN"), "B1");
        assertThatThrownBy(() -> invite("kc-minh", "STAFF", List.of(q2))).isInstanceOf(MemberAccessNotFoundException.class);
        assertThatThrownBy(() -> invite("kc-minh", "MANAGER", List.of(q1))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> invite("kc-minh", "STAFF", List.of())).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> invite("kc-hoa", "STAFF", List.of(q1))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> invite("kc-old", "STAFF", List.of(q1))).isInstanceOf(MemberAccessNotFoundException.class)
                .hasMessage("Merchant not found");
        assertThatThrownBy(() -> invite("kc-nobody", "STAFF", List.of(q1))).isInstanceOf(MemberAccessNotFoundException.class)
                .hasMessage("Merchant not found");
        assertThatThrownBy(() -> invite("kc-lan", "STAFF", List.of(q1, other)))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        assertThat(invitations()).isZero();
        invite("kc-minh", "STAFF", List.of(q1));
        invite("kc-lan", "STAFF", List.of());
        assertThat(invitations()).isEqualTo(2);
    }

    @Test
    @DisplayName("revoke: PENDING → REVOKED with who; again → nothing; MANAGER cannot revoke one it could not create")
    void revoking() {
        UUID mine = invite("kc-minh", "STAFF", List.of(q1)).invitationId();
        UUID ownersForQ2 = invite("kc-lan", "STAFF", List.of(q2)).invitationId();

        assertThat(revoke.revoke(MerchantId.of(m), mine, UserId.of("kc-minh"))).isEqualTo("REVOKED");
        assertThat(jdbc.queryForMap("SELECT status, revoked_by_member_id FROM merchant_invitations WHERE id = ?", mine))
                .containsEntry("status", "REVOKED").containsEntry("revoked_by_member_id", minh);
        Object updatedAt = jdbc.queryForObject("SELECT updated_at FROM merchant_invitations WHERE id = ?", Object.class, mine);
        assertThat(revoke.revoke(MerchantId.of(m), mine, UserId.of("kc-lan"))).isEqualTo("REVOKED");
        assertThat(jdbc.queryForObject("SELECT updated_at FROM merchant_invitations WHERE id = ?", Object.class, mine))
                .isEqualTo(updatedAt);

        assertThatThrownBy(() -> revoke.revoke(MerchantId.of(m), ownersForQ2, UserId.of("kc-minh")))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Invitation not found");
        assertThat(jdbc.queryForObject("SELECT status FROM merchant_invitations WHERE id = ?", String.class, ownersForQ2))
                .isEqualTo("PENDING");
    }

    @Test
    @DisplayName("revoke: an accepted one → 409 INVITATION_USED; STAFF and strangers: the same answer for a real and an unknown id")
    void revokeEdges() {
        UUID inv = invite("kc-lan", "STAFF", List.of(q1)).invitationId();
        jdbc.update("UPDATE merchant_invitations SET status = 'ACCEPTED', accepted_by_user_id = 'kc-x' WHERE id = ?", inv);
        assertThatThrownBy(() -> revoke.revoke(MerchantId.of(m), inv, UserId.of("kc-lan")))
                .isInstanceOf(MemberConflictException.class);

        for (UUID id : List.of(inv, UUID.randomUUID())) {
            assertThatThrownBy(() -> revoke.revoke(MerchantId.of(m), id, UserId.of("kc-hoa")))
                    .isInstanceOf(ForbiddenException.class);
            assertThatThrownBy(() -> revoke.revoke(MerchantId.of(m), id, UserId.of("kc-nobody")))
                    .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        }
        assertThatThrownBy(() -> revoke.revoke(MerchantId.of(insertMerchant("BUN")), inv, UserId.of("kc-lan")))
                .isInstanceOf(MemberAccessNotFoundException.class);
    }
}
