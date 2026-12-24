package com.dotran.oms.store.member;

import com.dotran.oms.store.support.PostgresIT;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V16 on a scratch schema migrated to V15: every stored owner_id is cleared, nothing else of the store changes. */
@DisplayName("V16: the stores' owner_id is cleared")
class FlywayV16MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v16_it";

    @BeforeEach
    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    /** Flyway on its own connections: none of the pool's gets another search_path. */
    private void migrate(String target) {
        Flyway.configure().dataSource(storeUrl(), postgres().getUsername(), postgres().getPassword())
                .locations("classpath:db/migration").schemas(SCHEMA).defaultSchema(SCHEMA).target(target).load().migrate();
    }

    private List<Map<String, Object>> storesWithoutOwner() {
        return jdbc.queryForList("SELECT to_jsonb(s) - 'owner_id' AS store FROM " + SCHEMA + ".stores s ORDER BY code")
                .stream().map(row -> Map.<String, Object>of("store", row.get("store").toString())).toList();
    }

    @Test
    void clearsEveryOwnerId() {
        migrate("15");
        UUID merchant = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".merchants (id, code, name, status, created_at, updated_at) "
                + "VALUES (?, 'TEA', 'Tea', 'ACTIVE', now(), now())", merchant);
        for (String code : List.of("A", "B", "C")) {
            jdbc.update("INSERT INTO " + SCHEMA + ".stores (id, merchant_id, name, code, owner_id, status) "
                    + "VALUES (?, ?, ?, ?, ?, 'ACTIVE')", UUID.randomUUID(), merchant, code, code,
                    code.equals("C") ? null : UUID.randomUUID());
        }
        List<Map<String, Object>> before = storesWithoutOwner();
        assertThat(count("SELECT count(owner_id) FROM " + SCHEMA + ".stores")).isEqualTo(2);

        migrate("16");

        assertThat(count("SELECT count(owner_id) FROM " + SCHEMA + ".stores")).isZero();
        assertThat(storesWithoutOwner()).hasSize(3).isEqualTo(before);
    }
}
