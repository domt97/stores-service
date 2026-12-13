package com.dotran.oms.store.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.InvitationDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.service.invitation.CreateInvitationService;
import com.dotran.oms.store.application.service.invitation.ListInvitationsService;
import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The list per actor (U15), keyset pages, and the plans of the two queries. */
@DisplayName("Invitation list")
class InvitationListIT extends PostgresIT {

    @Autowired private CreateInvitationService create;
    @Autowired private ListInvitationsService list;
    @Autowired private MerchantInvitationRepository repository;

    @Test
    @DisplayName("OWNER sees all; MANAGER only the STAFF invitations with ≥ 1 store all its own, also the OWNER's")
    void managerFilter() {
        UUID m = insertMerchant("PHO");
        insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        UUID minh = insertMember(m, "kc-minh", "MANAGER", "ACTIVE", 0);
        UUID q1 = insertStore(m, "Q1");
        UUID q2 = insertStore(m, "Q2");
        grantStore(minh, m, q1);
        MerchantId merchant = MerchantId.of(m);
        UUID visible = create.create(new CreateInvitationCmd(merchant, "STAFF", List.of(q1), UserId.of("kc-lan"))).invitationId();
        create.create(new CreateInvitationCmd(merchant, "STAFF", List.of(q1, q2), UserId.of("kc-lan")));
        create.create(new CreateInvitationCmd(merchant, "STAFF", List.of(), UserId.of("kc-lan")));
        create.create(new CreateInvitationCmd(merchant, "MANAGER", List.of(q1), UserId.of("kc-lan")));
        UUID own = create.create(new CreateInvitationCmd(merchant, "STAFF", List.of(q1), UserId.of("kc-minh"))).invitationId();
        // another merchant's invitation for the same manager-held store id cannot appear
        UUID bun = insertMerchant("BUN");
        insertMember(bun, "kc-x", "OWNER", "ACTIVE", 0);
        create.create(new CreateInvitationCmd(MerchantId.of(bun), "STAFF", List.of(), UserId.of("kc-x")));

        assertThat(list.list(merchant, UserId.of("kc-lan"), null, 50).items()).hasSize(5);
        assertThat(list.list(merchant, UserId.of("kc-minh"), null, 50).items()).extracting(InvitationDto::invitationId)
                .containsExactlyInAnyOrder(visible, own);
    }

    @Test
    @DisplayName("keyset: pages of 2 cover every invitation once; the stores are filled per page")
    void keyset() {
        UUID m = insertMerchant("PHO");
        insertMember(m, "kc-lan", "OWNER", "ACTIVE", 0);
        UUID q1 = insertStore(m, "Q1");
        for (int i = 0; i < 5; i++) {
            create.create(new CreateInvitationCmd(MerchantId.of(m), "STAFF", List.of(q1), UserId.of("kc-lan")));
        }
        List<UUID> seen = new ArrayList<>();
        UUID after = null;
        do {
            PageDto<InvitationDto> page = list.list(MerchantId.of(m), UserId.of("kc-lan"), after, 2);
            page.items().forEach(i -> {
                assertThat(i.storeIds()).containsExactly(q1);
                seen.add(i.invitationId());
            });
            after = page.nextAfter();
        } while (after != null);
        assertThat(seen).hasSize(5).doesNotHaveDuplicates();
        assertThat(repository.storesOf(MerchantId.of(m), List.of())).isEmpty();
    }

    @Test
    @DisplayName("the OWNER query and the exact MANAGER query use the merchant index and both child keys (seq scans off)")
    void plans() {
        String plans = tx.execute(s -> {
            jdbc.execute("SET LOCAL enable_seqscan = off");
            String owner = String.join("\n", jdbc.queryForList("EXPLAIN SELECT id FROM merchant_invitations "
                    + "WHERE merchant_id = '" + UUID.randomUUID() + "' ORDER BY id LIMIT 21", String.class));
            String manager = String.join("\n", new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc)
                    .queryForList("EXPLAIN " + com.dotran.oms.store.infrastructure.persistence
                                    .MerchantInvitationPersistenceAdapter.PAGE_MANAGER,
                            new org.springframework.jdbc.core.namedparam.MapSqlParameterSource()
                                    .addValue("merchantId", UUID.randomUUID()).addValue("manager", UUID.randomUUID())
                                    .addValue("after", UUID.randomUUID()).addValue("limit", 21), String.class));
            return owner + "\n" + manager;
        });
        assertThat(plans).contains("idx_merchant_invitations_merchant").contains("pk_merchant_invitation_stores")
                .contains("pk_merchant_member_stores");
    }
}
