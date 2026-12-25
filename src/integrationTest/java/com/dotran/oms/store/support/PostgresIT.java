package com.dotran.oms.store.support;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.store.application.config.CartItemsLimits;
import com.dotran.oms.store.application.config.ClockConfig;
import com.dotran.oms.store.application.config.OrderQuoteLimits;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.service.member.AssignMerchantOwnerService;
import com.dotran.oms.store.application.service.member.ListMemberStoresService;
import com.dotran.oms.store.application.service.member.ListMyMembershipsService;
import com.dotran.oms.store.application.service.member.RepublishMemberSnapshotsService;
import com.dotran.oms.store.application.service.merchant.CreateMerchantService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.UUID;

/**
 * Base of the integration tests (the first in stores-service): one Postgres 16 container for the whole run
 * ({@code wal_level=logical} for {@link WalSlot}: the outbox is always empty after commit, so the WAL is where the
 * published events are seen), Flyway V1..Vn into schema {@code store}, the JPA slice plus the persistence adapters and
 * the member services. No Kafka, no S3. Tests run without a surrounding transaction (each call commits); every table but
 * the Flyway history is truncated before each test.
 */
@DataJpaTest(showSql = false, properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.show_sql=false",
        "spring.flyway.schemas=store",
        "spring.flyway.default-schema=store"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(PostgresIT.Config.class)
public abstract class PostgresIT {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("store")
            .withUsername("postgres")
            .withPassword("postgres")
            // wal_level=logical: WalSlot reads the outbox inserts from the WAL, as Debezium would.
            .withCommand("postgres", "-c", "fsync=off", "-c", "wal_level=logical",
                    // CartItemsIT counts the statements of one read
                    "-c", "shared_preload_libraries=pg_stat_statements");

    static {
        POSTGRES.start(); // once per JVM; Testcontainers' Ryuk stops it
    }

    /** The shared container, also for the full-context tests. */
    public static PostgreSQLContainer<?> postgres() {
        return POSTGRES;
    }

    /** The JDBC URL into schema {@code store}. */
    public static String storeUrl() {
        return POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=store";
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=store";
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        // application.yaml sets its own Flyway connection: override all three.
        registry.add("spring.flyway.url", () -> url);
        registry.add("spring.flyway.user", POSTGRES::getUsername);
        registry.add("spring.flyway.password", POSTGRES::getPassword);
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected TransactionTemplate tx;

    @BeforeEach
    void truncate() {
        jdbc.execute("TRUNCATE TABLE merchant_registration_counters, merchant_invitation_stores, merchant_invitations, merchant_member_stores, merchant_members, outbox_events, product_collections, "
                + "store_collections, product_images, product_skus, store_products, store_availability, "
                + "store_business_hours, store_configs, store_addresses, stores, merchants");
    }

    protected int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    /** A merchant row, returns its id. */
    protected UUID insertMerchant(String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO merchants (id, code, name, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'ACTIVE', now(), now())", id, code, code + " name");
        return id;
    }

    /** A member row as the code writes it. */
    protected UUID insertMember(UUID merchantId, String userId, String role, String status, long version) {
        UUID id = UUID.randomUUID();
        insertMember(id, merchantId, userId, role, status, version);
        return id;
    }

    protected void insertMember(UUID id, UUID merchantId, String userId, String role, String status, long version) {
        jdbc.update("INSERT INTO merchant_members (id, merchant_id, user_id, role, status, version, created_at, "
                + "updated_at, updated_by_user_id) VALUES (?, ?, ?, ?, ?, ?, now(), now(), ?)",
                id, merchantId, userId, role, status, version, userId);
    }

    /** A store row of this merchant, returns its id. */
    protected UUID insertStore(UUID merchantId, String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO stores (id, merchant_id, name, code, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, merchantId, code, code);
        return id;
    }

    /** A TransactionTemplate with a 10 s deadline, for holding a real service's transaction open in a race test. */
    protected org.springframework.transaction.support.TransactionTemplate holding() {
        TransactionTemplate held = new TransactionTemplate(tx.getTransactionManager());
        held.setTimeout(10);
        return held;
    }

    /** Gives a member a store (as accept will). */
    protected void grantStore(UUID memberId, UUID merchantId, UUID storeId) {
        jdbc.update("INSERT INTO merchant_member_stores (member_id, store_id, merchant_id) VALUES (?, ?, ?)",
                memberId, storeId, merchantId);
    }

    @TestConfiguration
    @ComponentScan(basePackages = {
            "com.dotran.oms.store.infrastructure.persistence",
            "com.dotran.oms.store.infrastructure.mapper",
            "com.dotran.oms.store.application.mapper",
            "com.dotran.oms.store.common.mapper",
            "com.dotran.oms.core.mapper"
    })
    @Import({ClockConfig.class, CartItemsLimits.class, OrderQuoteLimits.class,
            com.dotran.oms.store.application.service.cartitems.GetCartItemsService.class,
            com.dotran.oms.store.application.service.orderquote.GetOrderQuoteService.class, OutboxEventHelper.class, MdcProperties.class, MdcPropagation.class,
            CreateMerchantService.class, AssignMerchantOwnerService.class, RepublishMemberSnapshotsService.class,
            ListMyMembershipsService.class, ListMemberStoresService.class,
            com.dotran.oms.store.application.service.invitation.InvitationCodeGenerator.class,
            com.dotran.oms.store.application.service.invitation.CreateInvitationService.class,
            com.dotran.oms.store.application.service.invitation.ListInvitationsService.class,
            com.dotran.oms.store.application.service.invitation.RevokeInvitationService.class,
            com.dotran.oms.store.application.service.invitation.AcceptInvitationService.class,
            com.dotran.oms.store.application.service.member.ListMembersService.class,
            com.dotran.oms.store.application.service.member.EditMemberService.class,
            com.dotran.oms.store.application.service.member.RemoveMemberService.class})
    static class Config {

        /** As Spring Boot configures the application ObjectMapper (ISO dates, Java time). */
        @Bean
        ObjectMapper objectMapper() {
            return Jackson2ObjectMapperBuilder.json().featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .build();
        }

        @Bean
        TransactionTemplate transactionTemplate(PlatformTransactionManager manager) {
            return new TransactionTemplate(manager);
        }
    }
}
