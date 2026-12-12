package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.service.merchant.CreateMerchantService;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Registration writes the merchant, its OWNER and the OWNER's snapshot in one transaction, or nothing. */
@DisplayName("Merchant registration with an OWNER")
class MerchantRegistrationIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private CreateMerchantService service;
    private WalSlot wal;

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "registration_it");
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
        jdbc.execute("DROP TRIGGER IF EXISTS fail_outbox ON outbox_events");
    }

    @Test
    @DisplayName("with a token: merchant + OWNER v0 (by the registrant) + one MerchantMemberChanged, one commit")
    void withRegistrant() throws Exception {
        service.create(CreateMerchantCmd.builder().code("pho").name("PhoMart").registrant(UserId.of("kc-lan")).build());

        Map<String, Object> owner = jdbc.queryForMap("SELECT * FROM merchant_members");
        assertThat(owner).containsEntry("user_id", "kc-lan").containsEntry("role", "OWNER")
                .containsEntry("status", "ACTIVE").containsEntry("version", 0L)
                .containsEntry("updated_by_user_id", "kc-lan");
        List<WalSlot.Change> outbox = wal.changes().stream().filter(c -> c.isOutbox() && c.op().equals("INSERT"))
                .toList();
        assertThat(outbox).singleElement();
        JsonNode payload = JSON.readTree(outbox.get(0).payload());
        assertThat(payload.get("eventType").asText()).isEqualTo("MerchantMemberChanged");
        assertThat(payload.get("memberId").asText()).isEqualTo(owner.get("id").toString());
        assertThat(payload.get("allStores").asBoolean()).isTrue();
        assertThat(payload.get("version").asLong()).isZero();
        assertThat(outbox.get(0).data()).contains("aggregate_id[uuid]:'" + owner.get("id") + "'");
    }

    @Test
    @DisplayName("without a token (optional mode): the merchant only, no member, no event")
    void withoutRegistrant() {
        service.create(CreateMerchantCmd.builder().code("pho").name("PhoMart").build());

        assertThat(count("SELECT count(*) FROM merchants")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM merchant_members")).isZero();
        assertThat(wal.changes().stream().filter(WalSlot.Change::isOutbox)).isEmpty();
    }

    @Test
    @DisplayName("the outbox insert fails: neither the merchant nor the OWNER is committed")
    void atomic() {
        jdbc.execute("CREATE OR REPLACE FUNCTION fail_outbox() RETURNS trigger AS $$ BEGIN "
                + "RAISE EXCEPTION 'outbox down'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER fail_outbox BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION fail_outbox()");

        assertThatThrownBy(() -> service.create(CreateMerchantCmd.builder().code("pho").name("PhoMart")
                .registrant(UserId.of("kc-lan")).build())).isInstanceOf(RuntimeException.class);

        assertThat(count("SELECT count(*) FROM merchants")).isZero();
        assertThat(count("SELECT count(*) FROM merchant_members")).isZero();
    }
}
