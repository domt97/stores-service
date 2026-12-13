package com.dotran.oms.store.application.event;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.event.OutboxEvent;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.store.support.ContractSchemas;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The payloads {@link OutboxEventHelper} builds, serialised as the outbox adapter does (application ObjectMapper,
 * through a tree), validate against the copied contract — the shape order-service's consumer checks (its
 * MemberSnapshotCmd): ACTIVE OWNER all stores, ACTIVE MANAGER its stores, REMOVED none with the last role.
 */
@DisplayName("MerchantMemberChanged payloads and the contract")
class MerchantMemberChangedContractTest {

    /** As Spring Boot configures the application ObjectMapper (ISO dates, Java time). */
    private static final ObjectMapper JSON = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    private static final Instant T0 = Instant.parse("2026-12-12T09:00:00Z");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final StoreId Q1 = StoreId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b1"));
    private static final StoreId Q2 = StoreId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));

    private final OutboxEventHelper helper = new OutboxEventHelper();

    private static MerchantMember member(MemberRole role, MemberStatus status, Set<StoreId> stores) {
        return new MerchantMember(MerchantMemberId.generateId(), M, UserId.of("kc-7f3a"), role, status, 3, stores, T0,
                T0, UserId.of("kc-admin"));
    }

    /** The JSON text the outbox stores: valueToTree, then a string (OutboxEventPersistenceAdapter.payloadJson). */
    private static JsonNode published(OutboxEvent event) throws Exception {
        return JSON.readTree(JSON.writeValueAsString(JSON.valueToTree(event.getPayload())));
    }

    @Test
    @DisplayName("ACTIVE OWNER, ACTIVE MANAGER and a REMOVED old OWNER validate; key = memberId; never who changed it")
    void samples() throws Exception {
        MerchantMember owner = member(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of());
        MerchantMember manager = member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q2, Q1));
        MerchantMember oldOwner = member(MemberRole.OWNER, MemberStatus.REMOVED, Set.of());
        for (MerchantMember m : new MerchantMember[]{owner, manager, oldOwner}) {
            OutboxEvent event = helper.createMerchantMemberChangedOutboxEvent(m, 4);
            JsonNode json = published(event);
            assertThat(ContractSchemas.validate("MerchantMemberChanged", json)).as(json.toString()).isEmpty();
            assertThat(event.getAggregateId()).isEqualTo(m.getId().getValue());
            assertThat(event.getAggregateType()).isEqualTo("MerchantMember");
            assertThat(event.getEventType()).isEqualTo("MerchantMemberChanged");
            assertThat(json.get("version").asLong()).isEqualTo(4);
            assertThat(json.get("occurredAt").isTextual()).isTrue();
            assertThat(json.toString()).doesNotContain("kc-admin");
        }
        JsonNode ownerJson = published(helper.createMerchantMemberChangedOutboxEvent(owner, 0));
        assertThat(ownerJson.get("allStores").booleanValue()).isTrue();
        assertThat(ownerJson.get("storeIds")).isEmpty();
        JsonNode managerJson = published(helper.createMerchantMemberChangedOutboxEvent(manager, 0));
        assertThat(managerJson.get("allStores").booleanValue()).isFalse();
        assertThat(managerJson.get("storeIds").toString())
                .isEqualTo("[\"" + Q1.getValue() + "\",\"" + Q2.getValue() + "\"]");
        JsonNode removedJson = published(helper.createMerchantMemberChangedOutboxEvent(oldOwner, 0));
        assertThat(removedJson.get("role").asText()).isEqualTo("OWNER");
        assertThat(removedJson.get("status").asText()).isEqualTo("REMOVED");
        assertThat(removedJson.get("allStores").booleanValue()).isFalse();
        assertThat(removedJson.get("storeIds")).isEmpty();
    }

    @Test
    @DisplayName("A2b shapes: an ACTIVE STAFF with no stores, an ex-OWNER rejoined as MANAGER (v+1)")
    void acceptShapes() throws Exception {
        MerchantMember staff = MerchantMember.newMember(M, UserId.of("kc-hoa"), MemberRole.STAFF, Set.of(),
                UserId.of("kc-hoa"), T0);
        MerchantMember rejoined = member(MemberRole.OWNER, MemberStatus.REMOVED, Set.of())
                .rejoin(MemberRole.MANAGER, Set.of(Q2, Q1), UserId.of("kc-7f3a"), T0).withVersion(4);
        for (MerchantMember m : new MerchantMember[]{staff, rejoined}) {
            JsonNode json = published(helper.createMerchantMemberChangedOutboxEvent(m, m.getVersion()));
            assertThat(ContractSchemas.validate("MerchantMemberChanged", json)).as(json.toString()).isEmpty();
            assertThat(json.get("allStores").booleanValue()).isFalse();
            assertThat(json.get("status").asText()).isEqualTo("ACTIVE");
        }
        JsonNode r = published(helper.createMerchantMemberChangedOutboxEvent(rejoined, 4));
        assertThat(r.get("role").asText()).isEqualTo("MANAGER");
        assertThat(r.get("version").asLong()).isEqualTo(4);
        assertThat(r.get("storeIds").toString()).isEqualTo("[\"" + Q1.getValue() + "\",\"" + Q2.getValue() + "\"]");
    }

    @Test
    @DisplayName("A3 shapes: a MANAGER edited to STAFF with no stores, a STAFF removed (last role, no stores)")
    void editShapes() throws Exception {
        MerchantMember manager = member(MemberRole.MANAGER, MemberStatus.ACTIVE, Set.of(Q1, Q2));
        MerchantMember demoted = manager.edit(MemberRole.STAFF, Set.of(), UserId.of("kc-lan"), T0).withVersion(3);
        MerchantMember removed = member(MemberRole.STAFF, MemberStatus.ACTIVE, Set.of(Q1))
                .remove(UserId.of("kc-lan"), T0).withVersion(5);

        JsonNode d = published(helper.createMerchantMemberChangedOutboxEvent(demoted, 3));
        assertThat(ContractSchemas.validate("MerchantMemberChanged", d)).as(d.toString()).isEmpty();
        assertThat(d.get("role").asText()).isEqualTo("STAFF");
        assertThat(d.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(d.get("storeIds").size()).isZero();
        assertThat(d.get("version").asLong()).isEqualTo(3);

        JsonNode r = published(helper.createMerchantMemberChangedOutboxEvent(removed, 5));
        assertThat(ContractSchemas.validate("MerchantMemberChanged", r)).as(r.toString()).isEmpty();
        assertThat(r.get("role").asText()).isEqualTo("STAFF");
        assertThat(r.get("status").asText()).isEqualTo("REMOVED");
        assertThat(r.get("allStores").booleanValue()).isFalse();
        assertThat(r.get("storeIds").size()).isZero();
        assertThat(r.toString()).doesNotContain("kc-lan");
    }

    @Test
    @DisplayName("the schema refuses the shapes the consumer would dead-letter")
    void negative() throws Exception {
        JsonNode owner = published(helper.createMerchantMemberChangedOutboxEvent(
                member(MemberRole.OWNER, MemberStatus.ACTIVE, Set.of()), 0));
        ObjectNode ownerWithoutAll = owner.deepCopy();
        ownerWithoutAll.put("allStores", false);
        assertThat(ContractSchemas.validate("MerchantMemberChanged", ownerWithoutAll)).isNotEmpty();

        JsonNode removed = published(helper.createMerchantMemberChangedOutboxEvent(
                member(MemberRole.STAFF, MemberStatus.REMOVED, Set.of()), 0));
        ObjectNode removedWithStores = removed.deepCopy();
        removedWithStores.putArray("storeIds").add(Q1.getValue().toString());
        assertThat(ContractSchemas.validate("MerchantMemberChanged", removedWithStores)).isNotEmpty();
    }
}
