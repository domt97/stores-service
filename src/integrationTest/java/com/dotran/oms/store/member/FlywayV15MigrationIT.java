package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.service.merchant.CreateMerchantService;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V15's count of the merchants that exist already (BR-MER-11): a scratch schema migrated to V14, seeded with every history
 * a merchant can have, then migrated to V15. The pool's connections are evicted around each test, so no other test gets
 * one with another search_path or time zone.
 */
@DisplayName("V15: existing merchants count for the account that registered them")
class FlywayV15MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v15_it";
    private static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");
    private static final Instant LATER = T0.plusSeconds(38 * 60);

    @Autowired private DataSource dataSource;
    @Autowired private CreateMerchantService service;
    private final TimeZone zone = TimeZone.getDefault();

    @BeforeEach
    @AfterEach
    void reset() {
        TimeZone.setDefault(zone);
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        evict();
    }

    private void evict() {
        ((HikariDataSource) dataSource).getHikariPoolMXBean().softEvictConnections();
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(storeUrl(), postgres().getUsername(), postgres().getPassword())
                .locations("classpath:db/migration").schemas(SCHEMA).defaultSchema(SCHEMA).target(target).load().migrate();
    }

    /** As Hibernate writes it: the UTC wall time in a TIMESTAMP. */
    private UUID merchant() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".merchants (id, code, name, status, created_at, updated_at) VALUES "
                        + "(?, ?, 'm', 'ACTIVE', CAST(? AS timestamptz) AT TIME ZONE 'UTC', now())",
                id, "M" + id.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT), Timestamp.from(T0));
        return id;
    }

    private void member(UUID merchant, String user, String role, String status, long version, Instant created, String by) {
        jdbc.update("INSERT INTO " + SCHEMA + ".merchant_members (id, merchant_id, user_id, role, status, version, "
                        + "created_at, updated_at, updated_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, now(), ?)",
                UUID.randomUUID(), merchant, user, role, status, version, Timestamp.from(created), by);
    }

    private Map<String, Integer> counters() {
        Map<String, Integer> found = new HashMap<>();
        jdbc.query("SELECT user_id, registered FROM " + SCHEMA + ".merchant_registration_counters",
                rs -> { found.put(rs.getString(1), rs.getInt(2)); });
        return found;
    }

    @Test
    @DisplayName("every history: only the account that registered the merchant is counted")
    void histories() {
        migrate("14");
        Instant registered = T0.plusMillis(80);
        for (int i = 0; i < 6; i++) { // more than the limit: kept
            member(merchant(), "many", "OWNER", "ACTIVE", 0, registered, "many");
        }
        member(merchant(), "republished", "OWNER", "ACTIVE", 3, registered, "republished");
        member(merchant(), "assigned", "OWNER", "ACTIVE", 0, LATER, "admin");

        UUID transferred = merchant(); // a → b
        member(transferred, "a1", "OWNER", "REMOVED", 1, registered, "admin");
        member(transferred, "b1", "OWNER", "ACTIVE", 0, LATER, "admin");
        UUID back = merchant(); // a → b → a
        member(back, "a2", "OWNER", "ACTIVE", 2, registered, "admin");
        member(back, "b2", "OWNER", "REMOVED", 1, LATER, "admin");
        UUID rejoined = merchant(); // a → b, a comes back by invitation
        member(rejoined, "a3", "MANAGER", "ACTIVE", 2, registered, "a3");
        member(rejoined, "b3", "OWNER", "ACTIVE", 0, LATER, "admin");
        UUID assignedThenMoved = merchant(); // nobody registered it with a token; the admin's OWNER is transferred away
        member(assignedThenMoved, "x4", "OWNER", "REMOVED", 1, LATER, "admin");
        member(assignedThenMoved, "y4", "OWNER", "ACTIVE", 0, LATER.plusSeconds(60), "admin");
        merchant(); // no member at all

        migrate("15");

        assertThat(counters()).containsExactlyInAnyOrderEntriesOf(
                Map.of("many", 6, "republished", 1, "a1", 1, "a2", 1, "a3", 1));
    }

    @Test
    @DisplayName("one minute either way is together, more is not")
    void window() {
        migrate("14");
        member(merchant(), "before", "OWNER", "ACTIVE", 0, T0.minusSeconds(60), "before");
        member(merchant(), "after", "OWNER", "ACTIVE", 0, T0.plusSeconds(60), "after");
        member(merchant(), "too-early", "OWNER", "ACTIVE", 0, T0.minusSeconds(61), "too-early");
        member(merchant(), "too-late", "OWNER", "ACTIVE", 0, T0.plusSeconds(61), "too-late");

        migrate("15");

        assertThat(counters()).containsOnlyKeys("before", "after");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"UTC", "Asia/Ho_Chi_Minh", "America/New_York"})
    @DisplayName("a merchant the service itself registered is counted, whatever the JVM's time zone")
    void realRegistration(String jvmZone) throws Exception {
        String v15 = new ClassPathResource("db/migration/V15__merchant_registration_counters.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        String backfill = v15.substring(v15.indexOf("INSERT INTO merchant_registration_counters"));
        TimeZone.setDefault(TimeZone.getTimeZone(jvmZone));

        boolean ran = false;
        for (int attempt = 0; !ran && attempt < 50; attempt++) {
            // The driver sets a session's time zone when it connects; the pool may still hold or open an older one.
            evict();
            ran = Boolean.TRUE.equals(tx.execute(status -> {
                if (!jvmZone.equals(jdbc.queryForObject("SELECT current_setting('TimeZone')", String.class))) {
                    return false;
                }
                service.create(CreateMerchantCmd.builder().code("PHO").name("Pho").registrant(UserId.of("kc-lan")).build());
                jdbc.execute("DELETE FROM merchant_registration_counters");
                jdbc.execute(backfill);
                return true;
            }));
            if (!ran) {
                Concurrency.sleep(50);
            }
        }

        assertThat(ran).as("a connection in " + jvmZone).isTrue();
        assertThat(count("SELECT registered FROM merchant_registration_counters WHERE user_id = 'kc-lan'")).isEqualTo(1);
    }
}
