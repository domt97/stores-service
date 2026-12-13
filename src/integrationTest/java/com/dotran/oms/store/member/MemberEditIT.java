package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.service.member.EditMemberService;
import com.dotran.oms.store.application.service.member.RemoveMemberService;
import com.dotran.oms.store.application.service.member.RepublishMemberSnapshotsService;
import com.dotran.oms.store.common.id.MerchantMemberId;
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

/**
 * Edit and remove against Postgres: what is written (row, stores, exactly one snapshot in the WAL), what is not (refusals,
 * no-ops, a stale version), removal deleting the store rows in the same transaction (so the REMOVED row can still be
 * locked and republished), and one transaction: a failing outbox insert leaves nothing.
 */
@DisplayName("Member edit and remove (writes, snapshots, one transaction)")
class MemberEditIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private EditMemberService edit;
    @Autowired private RemoveMemberService remove;
    @Autowired private RepublishMemberSnapshotsService republish;
    @Autowired private MerchantMemberRepository repository;
    private WalSlot wal;
    private UUID m;
    private UUID minh;
    private UUID hoa;
    private UUID q1;
    private UUID q2;
    private UUID q3;

    @BeforeEach
    void setUp() {
        wal = WalSlot.create(jdbc, "member_edit_it");
        m = insertMerchant("PHO");
        q1 = insertStore(m, "Q1");
        q2 = insertStore(m, "Q2");
        q3 = insertStore(m, "Q3");
        insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        minh = insertMember(m, "kc-minh", "MANAGER", "ACTIVE", 0);
        grantStore(minh, m, q1);
        grantStore(minh, m, q2);
        hoa = insertMember(m, "kc-hoa", "STAFF", "ACTIVE", 0);
        grantStore(hoa, m, q1);
    }

    @AfterEach
    void tearDown() {
        wal.drop();
        jdbc.execute("DROP TRIGGER IF EXISTS fail_outbox ON outbox_events");
    }

    private MemberDto edit(String by, UUID target, String role, List<UUID> stores, long version) {
        return edit.edit(new EditMemberCmd(MerchantId.of(m), MerchantMemberId.of(target), role, stores, version,
                UserId.of(by)));
    }

    private RemovedMemberDto remove(String by, UUID target) {
        return remove.remove(MerchantId.of(m), MerchantMemberId.of(target), UserId.of(by));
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

    private List<UUID> stores(UUID member) {
        return jdbc.queryForList("SELECT store_id FROM merchant_member_stores WHERE member_id = ? ORDER BY store_id::text",
                UUID.class, member);
    }

    private String row(UUID member) {
        return jdbc.queryForObject("SELECT role || '/' || status || '/' || version FROM merchant_members WHERE id = ?",
                String.class, member);
    }

    @Test
    @DisplayName("OWNER edits Hoa to MANAGER of {Q2,Q3}: row v1, stores replaced, exactly one snapshot with them")
    void ownerEdits() {
        MemberDto dto = edit("kc-lan", hoa, "MANAGER", List.of(q3, q2), 0);
        assertThat(dto.version()).isEqualTo(1);
        assertThat(row(hoa)).isEqualTo("MANAGER/ACTIVE/1");
        assertThat(stores(hoa)).containsExactlyInAnyOrder(q2, q3);
        assertThat(jdbc.queryForObject("SELECT updated_by_user_id FROM merchant_members WHERE id = ?", String.class, hoa))
                .isEqualTo("kc-lan");
        List<JsonNode> s = snapshots();
        assertThat(s).hasSize(1);
        assertThat(s.get(0).get("memberId").asText()).isEqualTo(hoa.toString());
        assertThat(s.get(0).get("role").asText()).isEqualTo("MANAGER");
        assertThat(s.get(0).get("version").asLong()).isEqualTo(1);
        assertThat(s.get(0).get("allStores").booleanValue()).isFalse();
        assertThat(s.get(0).get("storeIds")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder(q2.toString(), q3.toString());
    }

    @Test
    @DisplayName("MANAGER Minh moves Hoa from Q1 to Q2 (its own stores): written; then Q3, which it lacks: 404, nothing written")
    void managerMoves() {
        edit("kc-minh", hoa, "STAFF", List.of(q2), 0);
        assertThat(stores(hoa)).containsExactly(q2);
        wal.changes();
        assertThatThrownBy(() -> edit("kc-minh", hoa, "STAFF", List.of(q3), 1))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/1");
        assertThat(snapshots()).isEmpty();
    }

    @Test
    @DisplayName("refusals, a no-op and a stale version (different body) write nothing and publish nothing")
    void nothingWritten() {
        insertMember(m, "kc-tuan", "STAFF", "ACTIVE", 0);
        assertThatThrownBy(() -> edit("kc-tuan", hoa, "STAFF", List.of(q1), 0)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> edit("kc-minh", minh, "STAFF", List.of(q1), 0)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> edit("kc-stranger", hoa, "STAFF", List.of(q1), 0))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Merchant not found");
        UUID lanId = jdbc.queryForObject("SELECT id FROM merchant_members WHERE user_id = 'kc-lan'", UUID.class);
        assertThatThrownBy(() -> edit("kc-minh", lanId, "STAFF", List.of(q1), 0))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThatThrownBy(() -> remove("kc-minh", lanId))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThat(edit("kc-lan", hoa, "STAFF", List.of(q1), 0).version()).as("no-op").isZero();
        jdbc.update("UPDATE merchant_members SET version = 3 WHERE id = ?", hoa);
        assertThatThrownBy(() -> edit("kc-lan", hoa, "STAFF", List.of(q1, q2), 2))
                .isInstanceOf(MemberConflictException.class)
                .satisfies(e -> assertThat(((MemberConflictException) e).getCode()).isEqualTo("MEMBER_CHANGED"));
        assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/3");
        assertThat(stores(hoa)).containsExactly(q1);
        assertThat(snapshots()).isEmpty();
    }

    @Test
    @DisplayName("tenancy against the real SQL: another merchant's member id → 404 Member not found; another merchant's store → 404 Store not found; nothing written")
    void otherMerchant() {
        UUID other = insertMerchant("BUN");
        UUID otherStore = insertStore(other, "B1");
        UUID otherStaff = insertMember(other, "kc-xa", "STAFF", "ACTIVE", 0);
        grantStore(otherStaff, other, otherStore);
        wal.changes();
        assertThatThrownBy(() -> edit("kc-lan", otherStaff, "STAFF", List.of(), 0))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThatThrownBy(() -> remove("kc-lan", otherStaff))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThatThrownBy(() -> edit("kc-lan", hoa, "STAFF", List.of(q1, otherStore), 0))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        assertThatThrownBy(() -> edit("kc-minh", hoa, "STAFF", List.of(otherStore), 0))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Store not found");
        assertThat(row(otherStaff)).isEqualTo("STAFF/ACTIVE/0");
        assertThat(stores(otherStaff)).containsExactly(otherStore);
        assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/0");
        assertThat(stores(hoa)).containsExactly(q1);
        assertThat(snapshots()).isEmpty();
    }

    @Test
    @DisplayName("remove deletes the store rows in the same transaction; the REMOVED row can still be locked and republished")
    void removeDeletesStores() {
        RemovedMemberDto dto = remove("kc-lan", minh);
        assertThat(dto).isEqualTo(new RemovedMemberDto(minh, "REMOVED", 1));
        assertThat(row(minh)).isEqualTo("MANAGER/REMOVED/1");
        assertThat(stores(minh)).isEmpty();
        List<JsonNode> s = snapshots();
        assertThat(s).hasSize(1);
        assertThat(s.get(0).get("status").asText()).isEqualTo("REMOVED");
        assertThat(s.get(0).get("role").asText()).isEqualTo("MANAGER");
        assertThat(s.get(0).get("storeIds").size()).isZero();

        java.util.Optional<com.dotran.oms.store.domain.model.MerchantMember> locked =
                tx.execute(t -> repository.lock(MerchantMemberId.of(minh), MerchantId.of(m)));
        java.util.Optional<com.dotran.oms.store.domain.model.MerchantMember> shared =
                tx.execute(t -> repository.lockShared(MerchantMemberId.of(minh), MerchantId.of(m)));
        assertThat(locked.isPresent()).isTrue();
        assertThat(shared.isPresent()).isTrue();
        assertThat(republish.republish(new RepublishMembersCmd(MerchantId.of(m), null, UserId.of("kc-admin")))
                .busy()).isFalse();
        assertThat(row(minh)).isEqualTo("MANAGER/REMOVED/2");
    }

    @Test
    @DisplayName("remove repeated (Q5): the OWNER gets 200 with nothing written; MANAGER Minh removing its STAFF twice gets 404")
    void removeRepeated() {
        remove("kc-minh", hoa);
        wal.changes();
        assertThatThrownBy(() -> remove("kc-minh", hoa))
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
        assertThat(remove("kc-lan", hoa)).isEqualTo(new RemovedMemberDto(hoa, "REMOVED", 1));
        assertThat(row(hoa)).isEqualTo("STAFF/REMOVED/1");
        assertThat(snapshots()).isEmpty();
        assertThatThrownBy(() -> edit("kc-lan", hoa, "STAFF", List.of(q1), 1)).as("Q4")
                .isInstanceOf(MemberAccessNotFoundException.class).hasMessage("Member not found");
    }

    @Test
    @DisplayName("one transaction: the outbox insert fails after the row and store writes → no row, store or snapshot change")
    void atomic() {
        jdbc.execute("CREATE OR REPLACE FUNCTION fail_outbox() RETURNS trigger AS $$ BEGIN "
                + "RAISE EXCEPTION 'outbox down'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER fail_outbox BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION fail_outbox()");

        assertThatThrownBy(() -> edit("kc-lan", hoa, "MANAGER", List.of(q2), 0)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> remove("kc-lan", minh)).isInstanceOf(RuntimeException.class);

        assertThat(row(hoa)).isEqualTo("STAFF/ACTIVE/0");
        assertThat(stores(hoa)).containsExactly(q1);
        assertThat(row(minh)).isEqualTo("MANAGER/ACTIVE/0");
        assertThat(stores(minh)).containsExactlyInAnyOrder(q1, q2);
        assertThat(snapshots()).isEmpty();
    }
}
