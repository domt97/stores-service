package com.dotran.oms.store.member;

import com.dotran.oms.store.support.PostgresIT;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V18 on a scratch schema migrated to V17: small letters become capitals, whatever cannot be decided stops it. */
@DisplayName("V18: store codes are [A-Z0-9_]{1,20}")
class FlywayV18MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v18_it";

    private UUID tea;
    private UUID pho;

    @BeforeEach
    void before() {
        dropSchema();
        migrate("17");
        tea = merchant("TEA");
        pho = merchant("PHO");
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    /** Flyway on its own connections: none of the pool's gets another search_path. */
    private void migrate(String target) {
        Flyway.configure().dataSource(storeUrl(), postgres().getUsername(), postgres().getPassword())
                .locations("classpath:db/migration").schemas(SCHEMA).defaultSchema(SCHEMA).target(target).load().migrate();
    }

    private UUID merchant(String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".merchants (id, code, name, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'ACTIVE', now(), now())", id, code, code);
        return id;
    }

    private UUID store(UUID merchant, String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".stores (id, merchant_id, name, code, status) VALUES (?, ?, 'S', ?, 'ACTIVE')",
                id, merchant, code);
        return id;
    }

    private String code(UUID store) {
        return jdbc.queryForObject("SELECT code FROM " + SCHEMA + ".stores WHERE id = ?", String.class, store);
    }

    @Test
    @DisplayName("fitting codes stay, small ones become capitals, also the same code of two merchants; afterwards the rule holds")
    void capitals() {
        UUID fits = store(tea, "Q1_HUE");
        UUID small = store(tea, "q2_iI");
        UUID longest = store(tea, "a".repeat(20));
        UUID other = store(pho, "q1_hue");

        migrate("18");

        assertThat(code(fits)).isEqualTo("Q1_HUE");
        assertThat(code(small)).isEqualTo("Q2_II");
        assertThat(code(longest)).isEqualTo("A".repeat(20));
        assertThat(code(other)).isEqualTo("Q1_HUE");
        assertThat(jdbc.update("UPDATE " + SCHEMA + ".stores SET name = 'New name' WHERE id = ?", small)).isEqualTo(1);
        for (String bad : new String[]{"q3", "Q-3", "", "A".repeat(21), "\u0131", "Q3\n"}) {
            assertThatThrownBy(() -> store(tea, bad)).as("code %s", bad).hasMessageContaining("ck_stores_code");
        }
    }

    @Test
    @DisplayName("the store's currency is put in capitals; a value that is no currency code stays")
    void currencies() {
        String[][] cases = {{"vnd", "VND"}, {"Vnd", "VND"}, {"USD", "USD"}, {"1$2", "1$2"}, {"\u0131sk", "\u0131sk"}};
        UUID[] stores = new UUID[cases.length];
        for (int i = 0; i < cases.length; i++) {
            stores[i] = store(tea, "Q" + i);
            jdbc.update("INSERT INTO " + SCHEMA + ".store_configs (store_id, timezone, currency) "
                    + "VALUES (?, 'Asia/Ho_Chi_Minh', ?)", stores[i], cases[i][0]);
        }

        migrate("18");

        for (int i = 0; i < cases.length; i++) {
            assertThat(jdbc.queryForObject("SELECT currency FROM " + SCHEMA + ".store_configs WHERE store_id = ?",
                    String.class, stores[i])).as(cases[i][0]).isEqualTo(cases[i][1]);
        }
    }

    @Test
    @DisplayName("a code that does not fit stops it and names the store; nothing is changed, and it runs once corrected")
    void badCode_stops() {
        UUID small = store(tea, "q1");
        for (String bad : new String[]{"Q1-HUE", "Q 1", "\u0131", "A".repeat(21)}) {
            UUID store = store(tea, bad);
            assertThatThrownBy(() -> migrate("18")).as("code %s", bad).hasMessageContaining(store.toString());
            assertThat(code(small)).isEqualTo("q1");
            jdbc.update("DELETE FROM " + SCHEMA + ".stores WHERE id = ?", store);
        }

        migrate("18");

        assertThat(code(small)).isEqualTo("Q1");
    }

    @Test
    @DisplayName("two codes of one merchant that differ only in case stop it and name both stores")
    void sameInCapitals_stops() {
        UUID a = store(tea, "q1a");
        UUID b = store(tea, "Q1a");

        assertThatThrownBy(() -> migrate("18")).hasMessageContaining(a.toString()).hasMessageContaining(b.toString());

        assertThat(code(a)).isEqualTo("q1a");
    }
}
