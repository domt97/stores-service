package com.dotran.oms.store.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto;
import com.dotran.oms.store.application.service.invitation.AcceptInvitationService;
import com.dotran.oms.store.application.service.invitation.CreateInvitationService;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Accept against Postgres: what a success writes (member, stores, one snapshot), and that every refusal writes nothing. */
@DisplayName("Invitation accept")
class InvitationAcceptIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private CreateInvitationService create;
    @Autowired private AcceptInvitationService accept;
    private WalSlot wal;
    private UUID m;
    private UUID lan;
    private UUID minh;
    private UUID q1;
    private UUID q2;

    @BeforeEach
    void setUp() {
        wal = WalSlot.create(jdbc, "invitation_accept_it");
        m = insertMerchant("PHO");
        lan = insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        minh = insertMember(m, "kc-minh", "MANAGER", "ACTIVE", 0);
        q1 = insertStore(m, "Q1");
        q2 = insertStore(m, "Q2");
        grantStore(minh, m, q1);
        grantStore(minh, m, q2);
    }

    @AfterEach
    void tearDown() {
        wal.drop();
    }

    private String invite(String by, String role, List<UUID> stores) {
        return create.create(new CreateInvitationCmd(MerchantId.of(m), role, stores, UserId.of(by))).code();
    }

    private AcceptedInvitationDto accept(String code, String user) {
        return accept.accept(new AcceptInvitationCmd(code, UserId.of(user)));
    }

    private List<JsonNode> snapshots() {
        return wal.changes().stream().filter(c -> c.isOutbox() && c.op().equals("INSERT")).map(c -> {
            try {
                return JSON.readTree(c.payload());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    private String status(String code) {
        return jdbc.queryForObject("SELECT status FROM merchant_invitations ORDER BY created_at DESC LIMIT 1", String.class);
    }

    @Test
    @DisplayName("a new STAFF: member v0 with the invitation's stores, one snapshot (v0, STAFF, allStores false, sorted stores), ACCEPTED by the user")
    void newMember() {
        String code = invite("kc-minh", "STAFF", List.of(q2, q1));
        wal.changes();

        AcceptedInvitationDto dto = accept(code, "kc-hoa");

        assertThat(jdbc.queryForMap("SELECT role, status, version, updated_by_user_id FROM merchant_members WHERE id = ?",
                dto.memberId())).containsEntry("role", "STAFF").containsEntry("status", "ACTIVE")
                .containsEntry("version", 0L).containsEntry("updated_by_user_id", "kc-hoa");
        assertThat(count("SELECT count(*) FROM merchant_member_stores WHERE member_id = ?", dto.memberId())).isEqualTo(2);
        List<JsonNode> events = snapshots();
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.get("memberId").asText()).isEqualTo(dto.memberId().toString());
            assertThat(e.get("version").asLong()).isZero();
            assertThat(e.get("role").asText()).isEqualTo("STAFF");
            assertThat(e.get("allStores").asBoolean()).isFalse();
            List<String> sorted = java.util.stream.Stream.of(q1, q2).map(UUID::toString).sorted().toList();
            assertThat(e.get("storeIds").toString()).isEqualTo("[\"" + sorted.get(0) + "\",\"" + sorted.get(1) + "\"]");
        });
        assertThat(jdbc.queryForMap("SELECT status, accepted_by_user_id FROM merchant_invitations"))
                .containsEntry("status", "ACCEPTED").containsEntry("accepted_by_user_id", "kc-hoa");
    }

    @Test
    @DisplayName("a REMOVED ex-OWNER rejoins as MANAGER: same id, version + 1, one snapshot v+1")
    void rejoin() {
        UUID exOwner = insertMember(m, "kc-old", "OWNER", "REMOVED", 3);
        String code = invite("kc-lan", "MANAGER", List.of(q1));
        wal.changes();

        AcceptedInvitationDto dto = accept(code, "kc-old");

        assertThat(dto.memberId()).isEqualTo(exOwner);
        assertThat(jdbc.queryForMap("SELECT role, status, version FROM merchant_members WHERE id = ?", exOwner))
                .containsEntry("role", "MANAGER").containsEntry("status", "ACTIVE").containsEntry("version", 4L);
        assertThat(snapshots()).singleElement().satisfies(e -> {
            assertThat(e.get("version").asLong()).isEqualTo(4);
            assertThat(e.get("role").asText()).isEqualTo("MANAGER");
        });
    }

    @Test
    @DisplayName("an OWNER invitation with no stores: an ACTIVE STAFF with no store access")
    void noStores() {
        AcceptedInvitationDto dto = accept(invite("kc-lan", "STAFF", List.of()), "kc-hoa");
        assertThat(dto.storeIds()).isEmpty();
        assertThat(count("SELECT count(*) FROM merchant_member_stores WHERE member_id = ?", dto.memberId())).isZero();
    }

    @Test
    @DisplayName("refusals write nothing and leave the invitation PENDING (except used): used, invalid creator, already member, revoked, expired, unknown")
    void refusals() {
        String used = invite("kc-lan", "STAFF", List.of());
        accept(used, "kc-hoa");
        wal.changes();
        assertThatThrownBy(() -> accept(used, "kc-hoa")).isInstanceOf(MemberConflictException.class)
                .hasFieldOrPropertyWithValue("code", "INVITATION_USED");
        assertThatThrownBy(() -> accept(used, "kc-other")).hasFieldOrPropertyWithValue("code", "INVITATION_USED");

        String already = invite("kc-lan", "STAFF", List.of());
        assertThatThrownBy(() -> accept(already, "kc-minh")).hasFieldOrPropertyWithValue("code", "ALREADY_MEMBER");
        assertThatThrownBy(() -> accept(already, "kc-lan")).as("creator accepting its own")
                .hasFieldOrPropertyWithValue("code", "ALREADY_MEMBER");

        String byMinh = invite("kc-minh", "STAFF", List.of(q1));
        jdbc.update("DELETE FROM merchant_member_stores WHERE member_id = ? AND store_id = ?", minh, q1); // U12
        assertThatThrownBy(() -> accept(byMinh, "kc-tuan")).hasFieldOrPropertyWithValue("code", "INVITATION_INVALID");

        String revoked = invite("kc-lan", "STAFF", List.of());
        jdbc.update("UPDATE merchant_invitations SET status = 'REVOKED', revoked_by_member_id = ? "
                + "WHERE status = 'PENDING' AND created_at = (SELECT max(created_at) FROM merchant_invitations)", lan);
        assertThatThrownBy(() -> accept(revoked, "kc-tuan")).isInstanceOf(MemberAccessNotFoundException.class);

        String expired = invite("kc-lan", "STAFF", List.of());
        jdbc.update("UPDATE merchant_invitations SET created_at = now() - interval '8 days', "
                + "expires_at = now() - interval '1 day' WHERE status = 'PENDING' AND accepted_by_user_id IS NULL "
                + "AND created_at = (SELECT max(created_at) FROM merchant_invitations)");
        assertThatThrownBy(() -> accept(expired, "kc-tuan")).isInstanceOf(MemberAccessNotFoundException.class);
        assertThatThrownBy(() -> accept("B".repeat(43), "kc-tuan")).isInstanceOf(MemberAccessNotFoundException.class);

        assertThat(snapshots()).isEmpty();
        assertThat(count("SELECT count(*) FROM merchant_members WHERE user_id IN ('kc-tuan', 'kc-other')")).isZero();
        assertThat(count("SELECT count(*) FROM merchant_invitations WHERE status = 'PENDING'")).isEqualTo(3);
    }
}
