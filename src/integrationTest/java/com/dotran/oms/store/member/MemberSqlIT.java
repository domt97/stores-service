package com.dotran.oms.store.member;

import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.model.MerchantMember;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V12 by constraint name: the member CHECKs, one ACTIVE OWNER, the composite foreign keys, ownerId optional. */
@DisplayName("V12 merchant_members SQL")
class MemberSqlIT extends PostgresIT {

    @Autowired private MerchantMemberRepository repository;

    private UUID store(UUID merchantId, String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO stores (id, merchant_id, name, code, owner_id, status) VALUES (?, ?, ?, ?, NULL, 'ACTIVE')",
                id, merchantId, code, code);
        return id;
    }

    private void refused(Runnable write, String constraint) {
        assertThatThrownBy(write::run).as(constraint).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining(constraint);
    }

    @Test
    @DisplayName("role, status, version and user CHECKs; one membership per (merchant, user)")
    void checks() {
        UUID m = insertMerchant("PHO");
        refused(() -> insertMember(m, "u1", "ADMIN", "ACTIVE", 0), "ck_merchant_members_role");
        refused(() -> insertMember(m, "u1", "STAFF", "GONE", 0), "ck_merchant_members_status");
        refused(() -> insertMember(m, "u1", "STAFF", "ACTIVE", -1), "ck_merchant_members_version");
        refused(() -> insertMember(m, "", "STAFF", "ACTIVE", 0), "ck_merchant_members_user");
        insertMember(m, "u1", "STAFF", "ACTIVE", 0);
        refused(() -> insertMember(m, "u1", "MANAGER", "REMOVED", 0), "uk_merchant_members_merchant_user");
        // the same user in another merchant is fine
        insertMember(insertMerchant("BUN"), "u1", "STAFF", "ACTIVE", 0);
    }

    @Test
    @DisplayName("at most one ACTIVE OWNER per merchant; a REMOVED OWNER does not count")
    void oneOwner() {
        UUID m = insertMerchant("PHO");
        insertMember(m, "lan", "OWNER", "ACTIVE", 0);
        insertMember(m, "old", "OWNER", "REMOVED", 3);
        refused(() -> insertMember(m, "tuan", "OWNER", "ACTIVE", 0), "uk_merchant_members_one_owner");
        insertMember(insertMerchant("BUN"), "tuan", "OWNER", "ACTIVE", 0);
    }

    @Test
    @DisplayName("merchant_member_stores: member and store must belong to the row's merchant (composite keys)")
    void compositeKeys() {
        UUID pho = insertMerchant("PHO");
        UUID bun = insertMerchant("BUN");
        UUID hoa = insertMember(pho, "hoa", "STAFF", "ACTIVE", 0);
        UUID q1 = store(pho, "Q1");
        UUID other = store(bun, "B1");
        String insert = "INSERT INTO merchant_member_stores (member_id, store_id, merchant_id) VALUES (?, ?, ?)";

        assertThat(jdbc.update(insert, hoa, q1, pho)).isEqualTo(1);
        refused(() -> jdbc.update(insert, hoa, other, pho), "fk_merchant_member_stores_store");
        refused(() -> jdbc.update(insert, hoa, other, bun), "fk_merchant_member_stores_member");
        refused(() -> jdbc.update(insert, hoa, q1, pho), "pk_merchant_member_stores");
    }

    @Test
    @DisplayName("the version guards: a stale version writes nothing (empty); the right one moves it by 1, scoped by merchant")
    void versionGuards() {
        UUID m = insertMerchant("PHO");
        UUID id = insertMember(m, "lan", "OWNER", "ACTIVE", 3);
        MerchantId merchant = MerchantId.of(m);
        MerchantMemberId memberId = MerchantMemberId.of(id);

        tx.executeWithoutResult(s -> {
            MerchantMember locked = repository.lock(memberId, merchant).orElseThrow();
            MerchantMember removed = locked.remove(com.dotran.oms.core.domain.id.UserId.of("kc-admin"),
                    java.time.Instant.now());
            assertThat(repository.update(removed, 2)).isEmpty();
            assertThat(repository.bumpVersion(memberId, merchant, 2)).isEmpty();
            assertThat(repository.bumpVersion(memberId, MerchantId.of(UUID.randomUUID()), 3)).isEmpty();
            assertThat(repository.lock(memberId, MerchantId.of(UUID.randomUUID()))).isEmpty();
            assertThat(repository.update(removed, 3)).contains(4L);
            assertThat(repository.bumpVersion(memberId, merchant, 4)).contains(5L);
        });
        assertThat(jdbc.queryForMap("SELECT status, version, updated_by_user_id FROM merchant_members WHERE id = ?", id))
                .containsEntry("status", "REMOVED").containsEntry("version", 5L)
                .containsEntry("updated_by_user_id", "kc-admin");
    }

    @Test
    @DisplayName("stores.owner_id accepts NULL (expand step); (id, merchant_id) is unique")
    void storesChanges() {
        UUID pho = insertMerchant("PHO");
        UUID q1 = store(pho, "Q1");
        assertThat(count("SELECT count(*) FROM stores WHERE id = ? AND owner_id IS NULL", q1)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pg_constraint WHERE conname = 'uk_stores_id_merchant'")).isEqualTo(1);
    }
}
