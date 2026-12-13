package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.service.member.ListMembersService;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.store.infrastructure.persistence.MerchantMemberPersistenceAdapter;
import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The member list against Postgres (U15, Q6): the OWNER and MANAGER queries agree row by row with
 * {@link MerchantMember#isListedFor}, over ACTIVE OWNER and MANAGER actors; keyset paging; each item's stores read in the
 * same statement; an actor that changed after its read gets an empty page; the plans use the V14 index for the main scan.
 */
@DisplayName("Member list (SQL vs isListedFor, keyset, plans)")
class MemberListIT extends PostgresIT {

    @Autowired private ListMembersService service;
    @Autowired private MerchantMemberRepository repository;
    private UUID m;
    private UUID lan;
    private UUID minh;
    private UUID thao;
    private final List<UUID> all = new ArrayList<>();

    @BeforeEach
    void setUp() {
        all.clear();
        m = insertMerchant("PHO");
        UUID q1 = insertStore(m, "Q1");
        UUID q2 = insertStore(m, "Q2");
        UUID q3 = insertStore(m, "Q3");
        lan = member("kc-lan", "OWNER", "ACTIVE");
        minh = member("kc-minh", "MANAGER", "ACTIVE", q1, q2);
        thao = member("kc-thao", "MANAGER", "ACTIVE", q1);
        member("kc-hoa", "STAFF", "ACTIVE", q1);
        member("kc-an", "STAFF", "ACTIVE", q1, q2);
        member("kc-binh", "STAFF", "ACTIVE", q1, q3);
        member("kc-cuong", "STAFF", "ACTIVE");
        member("kc-dung", "STAFF", "REMOVED");
        member("kc-old", "OWNER", "REMOVED");
        member("kc-ex", "MANAGER", "REMOVED");
        // another merchant with a STAFF on a store id that the MANAGER also holds in name only: never listed here
        UUID other = insertMerchant("BUN");
        UUID otherStore = insertStore(other, "B1");
        insertMember(other, "kc-lan", "OWNER", "ACTIVE", 0);
        UUID otherStaff = insertMember(other, "kc-xa", "STAFF", "ACTIVE", 0);
        grantStore(otherStaff, other, otherStore);
    }

    private UUID member(String user, String role, String status, UUID... stores) {
        UUID id = insertMember(m, user, role, status, 0);
        for (UUID s : stores) {
            grantStore(id, m, s);
        }
        all.add(id);
        return id;
    }

    private MerchantMember load(UUID id) {
        return tx.execute(s -> repository.lockShared(MerchantMemberId.of(id), MerchantId.of(m))).orElseThrow();
    }

    private List<MemberDto> listAll(String user, int pageSize) {
        List<MemberDto> items = new ArrayList<>();
        UUID after = null;
        do {
            PageDto<MemberDto> page = service.list(MerchantId.of(m), UserId.of(user), after, pageSize);
            assertThat(page.items().size()).isLessThanOrEqualTo(pageSize);
            items.addAll(page.items());
            after = page.nextAfter();
        } while (after != null);
        return items;
    }

    @Test
    @DisplayName("OWNER, MANAGER Minh {Q1,Q2} and MANAGER Thao {Q1}: the SQL returns exactly the members isListedFor accepts, in id order, each with its own stores")
    void sqlAgreesWithPredicate() {
        Map<UUID, MerchantMember> rows = all.stream().collect(Collectors.toMap(id -> id, this::load));
        for (Map.Entry<UUID, String> actor : Map.of(lan, "kc-lan", minh, "kc-minh", thao, "kc-thao").entrySet()) {
            MerchantMember a = rows.get(actor.getKey());
            Set<UUID> expected = rows.values().stream().filter(t -> t.isListedFor(a))
                    .map(t -> t.getId().getValue()).collect(Collectors.toSet());
            List<MemberDto> listed = listAll(actor.getValue(), 2);
            assertThat(listed).extracting(MemberDto::memberId).as(actor.getValue())
                    .doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expected);
            assertThat(listed).extracting(d -> d.memberId().toString()).isSorted();
            for (MemberDto d : listed) {
                MerchantMember t = rows.get(d.memberId());
                assertThat(d.storeIds()).isEqualTo(t.snapshotStoreIds().stream().map(StoreId::getValue).toList());
                assertThat(d.status()).isEqualTo("ACTIVE");
                assertThat(d.userId()).isEqualTo(t.getUserId().getValue());
                assertThat(d.version()).isEqualTo(t.getVersion());
            }
        }
        // spot checks of the matrix (the predicate itself is unit-tested)
        assertThat(listAll("kc-lan", 50)).hasSize(7);
        assertThat(listAll("kc-minh", 50)).extracting(MemberDto::userId)
                .containsExactlyInAnyOrder("kc-minh", "kc-hoa", "kc-an");
        assertThat(listAll("kc-thao", 50)).extracting(MemberDto::userId).containsExactlyInAnyOrder("kc-thao", "kc-hoa");
    }

    @Test
    @DisplayName("an actor changed after its read gets an empty page: a MANAGER demoted to STAFF, an OWNER removed by a transfer")
    void staleActor() {
        MerchantMember minhAsRead = load(minh);
        MerchantMember lanAsRead = load(lan);
        jdbc.update("UPDATE merchant_members SET role = 'STAFF', version = version + 1 WHERE id = ?", minh);
        jdbc.update("UPDATE merchant_members SET status = 'REMOVED', version = version + 1 WHERE id = ?", lan);
        assertThat(repository.pageMembers(minhAsRead, null, 50)).isEmpty();
        assertThat(repository.pageMembers(lanAsRead, null, 50)).isEmpty();
    }

    @Test
    @DisplayName("query plans (after ANALYZE, seq scans off): the main relation mm is scanned by idx_merchant_members_merchant with merchant_id in the Index Cond, for both exact queries")
    void plans() {
        jdbc.execute("ANALYZE merchant_members");
        jdbc.execute("ANALYZE merchant_member_stores");
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(jdbc);
        for (String sql : List.of(MerchantMemberPersistenceAdapter.PAGE_MEMBERS_OWNER,
                MerchantMemberPersistenceAdapter.PAGE_MEMBERS_MANAGER)) {
            List<String> plan = tx.execute(s -> {
                jdbc.execute("SET LOCAL enable_seqscan = off");
                return named.queryForList("EXPLAIN " + sql, new MapSqlParameterSource()
                        .addValue("merchantId", m).addValue("self", minh).addValue("after", null)
                        .addValue("limit", 21), String.class);
            });
            String text = String.join("\n", plan);
            int scan = -1;
            for (int i = 0; i < plan.size(); i++) {
                if (plan.get(i).contains("Index Scan using idx_merchant_members_merchant on merchant_members mm")) {
                    scan = i;
                }
            }
            assertThat(scan).as(text).isNotNegative();
            assertThat(plan.get(scan + 1)).as(text).contains("Index Cond:").contains("merchant_id =");
            assertThat(text).as(text).doesNotContain("Seq Scan on merchant_members mm");
        }
    }

    @Test
    @DisplayName("keyset: pages of 1 visit every listed member once; nothing from the other merchant")
    void keyset() {
        List<MemberDto> pages = listAll("kc-lan", 1);
        assertThat(pages).hasSize(7).extracting(MemberDto::memberId).doesNotHaveDuplicates();
        assertThat(pages).extracting(MemberDto::userId).doesNotContain("kc-xa", "kc-dung", "kc-old", "kc-ex");
        Set<UUID> seen = new HashSet<>(pages.stream().map(MemberDto::memberId).toList());
        assertThat(seen).isSubsetOf(all);
    }
}
