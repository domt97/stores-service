package com.dotran.oms.store.cartitems;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.command.cartitems.GetCartItemsCmd;
import com.dotran.oms.store.application.command.orderquote.GetOrderQuoteCmd;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;
import com.dotran.oms.store.application.dto.cartitems.StoreKey;
import com.dotran.oms.store.application.dto.cartitems.StoreSku;
import com.dotran.oms.store.application.dto.orderquote.OrderQuoteDto;
import com.dotran.oms.store.application.repository.StoreProductRepository;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.application.service.cartitems.CartItemsBusyException;
import com.dotran.oms.store.application.service.orderquote.OrderQuoteBusyException;
import com.dotran.oms.store.application.usecase.cartitems.GetCartItemsUseCase;
import com.dotran.oms.store.application.usecase.orderquote.GetOrderQuoteUseCase;
import com.dotran.oms.store.domain.enums.AvailabilityType;
import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.enums.OpenReason;
import com.dotran.oms.store.domain.enums.ProductSkuStatus;
import com.dotran.oms.store.domain.enums.ProductStatus;
import com.dotran.oms.store.infrastructure.persistence.StoreProductPersistenceAdapter;
import com.dotran.oms.store.infrastructure.persistence.entity.StoreAvailabilityEntity;
import com.dotran.oms.store.infrastructure.persistence.jpa.SpringDataStoreAvailabilityRepository;
import com.dotran.oms.store.support.Concurrency;
import com.dotran.oms.store.support.PostgresIT;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The cart's read on Postgres: exact pairs, the picture, the number of statements, the index, the deadline and the permits. */
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=12")
@DisplayName("cart-items on Postgres")
class CartItemsIT extends PostgresIT {

    @Autowired private GetCartItemsUseCase cartItems;
    @Autowired private GetOrderQuoteUseCase orderQuote;
    @Autowired private SpringDataStoreAvailabilityRepository windows;
    @Autowired private DataSource dataSource;
    @Autowired private StoreRepository storeRepository;
    @Autowired private StoreProductRepository storeProductRepository;

    private UUID merchantA;
    private UUID merchantB;
    private UUID storeA;
    private UUID storeB;

    @BeforeEach
    void seed() {
        merchantA = insertMerchant("CARTA");
        merchantB = insertMerchant("CARTB");
        storeA = openStore(merchantA, "A1");
        storeB = openStore(merchantB, "B1");
    }

    /** A store open the whole day, every day. */
    private UUID openStore(UUID merchant, String code) {
        UUID store = insertStore(merchant, code);
        jdbc.update("INSERT INTO store_configs (store_id, auto_accept_order, allow_preorder, timezone, currency) "
                + "VALUES (?, false, false, 'Asia/Ho_Chi_Minh', 'VND')", store);
        jdbc.update("INSERT INTO store_addresses (store_id, city) VALUES (?, 'HCM')", store);
        for (DayOfWeek day : DayOfWeek.values()) {
            jdbc.update("INSERT INTO store_business_hours (store_id, day_of_week, opening_time, closing_time, is_closed) "
                    + "VALUES (?, ?, '00:00', '23:59:59.999999', false)", store, day.name());
        }
        return store;
    }

    private UUID product(UUID store, String name, String status, String thumbnail) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO store_products (id, store_id, name, status, thumbnail_url, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, now(), now())", id, store, name, status, thumbnail);
        return id;
    }

    private void sku(UUID store, UUID product, String code, String status) {
        jdbc.update("INSERT INTO product_skus (id, product_id, store_id, sku, name, price, currency, status, created_at, "
                + "updated_at) VALUES (?, ?, ?, ?, 'M', 35000, 'VND', ?, now(), now())", UUID.randomUUID(), product, store,
                code, status);
    }

    private void image(UUID product, String url, Integer order) {
        jdbc.update("INSERT INTO product_images (product_id, image_url, display_order, created_at) VALUES (?, ?, ?, now())",
                product, url, order);
    }

    private static GetCartItemsCmd.StoreItems items(UUID merchant, UUID store, String... codes) {
        return new GetCartItemsCmd.StoreItems(MerchantId.of(merchant), StoreId.of(store), Arrays.asList(codes));
    }

    private List<CartItemsDto.StoreItems> read(GetCartItemsCmd.StoreItems... items) {
        return cartItems.get(new GetCartItemsCmd(List.of(items))).stores();
    }

    @Test
    @DisplayName("the same code in two stores: each its own product; raw statuses; a removed SKU is not found")
    void exactPairs() {
        sku(storeA, product(storeA, "Tea A", "ACTIVE", null), "TEA", "INACTIVE");
        sku(storeB, product(storeB, "Tea B", "INACTIVE", null), "TEA", "ACTIVE");
        sku(storeB, product(storeB, "Only B", "ACTIVE", null), "CAKE", "ACTIVE");
        sku(storeA, product(storeA, "Gone", "ACTIVE", null), "GONE", "ACTIVE");
        jdbc.update("UPDATE product_skus SET removed_at = now() WHERE sku = 'GONE'");
        jdbc.update("UPDATE merchants SET status = 'SUSPENDED' WHERE id = ?", merchantB);

        List<CartItemsDto.StoreItems> stores = read(items(merchantB, storeB, "TEA"), items(merchantA, storeA, "CAKE", "TEA", "GONE"));

        assertThat(stores).extracting(CartItemsDto.StoreItems::storeId).containsExactly(storeB, storeA);
        assertThat(stores).extracting(CartItemsDto.StoreItems::merchantStatus)
                .containsExactly(MerchantStatus.SUSPENDED, MerchantStatus.ACTIVE);
        assertThat(stores).allSatisfy(s -> assertThat(s.openStatus().open()).isTrue());
        CartItemsDto.Item teaB = stores.get(0).skus().get(0);
        assertThat(teaB.productName()).isEqualTo("Tea B");
        assertThat(teaB.productStatus()).isEqualTo(ProductStatus.INACTIVE);
        assertThat(stores.get(1).skus()).extracting(CartItemsDto.Item::found).containsExactly(false, true, false);
        CartItemsDto.Item teaA = stores.get(1).skus().get(1);
        assertThat(teaA.productName()).isEqualTo("Tea A");
        assertThat(teaA.status()).isEqualTo(ProductSkuStatus.INACTIVE);
        assertThat(teaA.price()).isEqualByComparingTo("35000");
        assertThat(teaA.skuName()).isEqualTo("M");
        // the query itself returns only the asked pairs: no row of another store that sells the same code
        assertThat(storeProductRepository.findCartItemRows(List.of(new StoreSku(StoreId.of(storeA), SKU.of("TEA")),
                new StoreSku(StoreId.of(storeA), SKU.of("CAKE"))))).singleElement()
                .satisfies(row -> assertThat(row.storeId()).isEqualTo(storeA));
    }

    @Test
    @DisplayName("another merchant's store looks exactly like one that does not exist, also when both merchants are in the request")
    void wrongMerchant() {
        sku(storeB, product(storeB, "Tea B", "ACTIVE", null), "TEA", "ACTIVE");
        UUID unknown = UUID.randomUUID();
        List<CartItemsDto.StoreItems> stores = read(items(merchantA, storeB, "TEA"), items(merchantB, storeA, "TEA"),
                items(merchantA, unknown, "TEA"));
        assertThat(stores).containsExactly(
                CartItemsDto.StoreItems.notFound(merchantA, storeB, List.of(CartItemsDto.Item.notFound("TEA"))),
                CartItemsDto.StoreItems.notFound(merchantB, storeA, List.of(CartItemsDto.Item.notFound("TEA"))),
                CartItemsDto.StoreItems.notFound(merchantA, unknown, List.of(CartItemsDto.Item.notFound("TEA"))));
        // the port itself keeps the exact pairs (system rule 4), whatever its caller does with them
        assertThat(storeRepository.findAllByMerchantAndStore(List.of(
                new StoreKey(MerchantId.of(merchantA), StoreId.of(storeB)),
                new StoreKey(MerchantId.of(merchantB), StoreId.of(storeA))))).isEmpty();
    }

    @Test
    @DisplayName("codes with a comma, quotes, a backslash, braces, spaces or the word NULL are matched exactly")
    void unusualCodes() {
        UUID p = product(storeA, "Odd", "ACTIVE", null);
        String[] codes = {"a,b", "\"", "\\", "{x}", "NULL", " lead", "trail ", "'; --", "trà"};
        for (String code : codes) {
            sku(storeA, p, code, "ACTIVE");
        }
        List<CartItemsDto.Item> found = read(items(merchantA, storeA, codes)).get(0).skus();
        assertThat(found).extracting(CartItemsDto.Item::sku).containsExactly(codes);
        assertThat(found).allMatch(CartItemsDto.Item::found);
        assertThat(read(items(merchantA, storeA, "a", "b", "null", "lead", "trail", "x", null)).get(0).skus())
                .noneMatch(CartItemsDto.Item::found);
    }

    @Test
    @DisplayName("picture: the thumbnail; blank or none: the first image, null orders last, then the oldest; none: null")
    void picture() {
        UUID thumb = product(storeA, "thumb", "ACTIVE", "https://img.test/thumb.jpg");
        image(thumb, "https://img.test/other.jpg", 0);
        UUID ordered = product(storeA, "ordered", "ACTIVE", "  ");
        image(ordered, "https://img.test/null.jpg", null);
        image(ordered, "https://img.test/two.jpg", 2);
        image(ordered, "https://img.test/one.jpg", 1);
        image(ordered, "https://img.test/one-later.jpg", 1);
        UUID none = product(storeA, "none", "ACTIVE", null);
        sku(storeA, thumb, "T", "ACTIVE");
        sku(storeA, ordered, "O", "ACTIVE");
        sku(storeA, none, "N", "ACTIVE");
        assertThat(read(items(merchantA, storeA, "T", "O", "N")).get(0).skus())
                .extracting(CartItemsDto.Item::thumbnailUrl)
                .containsExactly("https://img.test/thumb.jpg", "https://img.test/one.jpg", null);
    }

    @Test
    @DisplayName("a window covering now closes only its store; order-quote says the same")
    void window() {
        StoreAvailabilityEntity window = new StoreAvailabilityEntity();
        window.setId(UUID.randomUUID());
        window.setStoreId(storeA);
        window.setType(AvailabilityType.HOLIDAY);
        window.setStartTime(Instant.now().minusSeconds(60));
        window.setEndTime(Instant.now().plusSeconds(600));
        window.setCreatedAt(Instant.now());
        window.setUpdatedAt(Instant.now());
        windows.saveAndFlush(window);

        List<CartItemsDto.StoreItems> stores = read(items(merchantA, storeA, "X"), items(merchantB, storeB, "X"));
        assertThat(stores.get(0).openStatus().reasons()).containsExactly(OpenReason.CLOSED_WINDOW);
        assertThat(stores.get(1).openStatus().open()).isTrue();
        OrderQuoteDto quote = orderQuote.get(GetOrderQuoteCmd.builder().merchantId(MerchantId.of(merchantA))
                .storeId(StoreId.of(storeA)).skus(List.of()).build());
        assertThat(quote.openStatus()).isEqualTo(stores.get(0).openStatus());
    }

    /** Statements the database has run for this read, from the server itself: Hibernate's and JDBC's alike. */
    private long statements(GetCartItemsCmd.StoreItems... items) {
        List<String> seen = new ArrayList<>();
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
        jdbc.execute("SELECT pg_stat_statements_reset()");
        read(items);
        jdbc.query("SELECT query, calls FROM pg_stat_statements WHERE query ILIKE 'select%' "
                + "AND query NOT ILIKE '%pg_stat_statements%' AND calls > 0", rs -> {
            for (int i = 0; i < rs.getInt("calls"); i++) {
                seen.add(rs.getString("query"));
            }
        });
        return seen.size();
    }

    @Test
    @DisplayName("four statements, for 1 store and for 10 stores with 100 codes")
    void fourStatements() {
        List<GetCartItemsCmd.StoreItems> ten = new ArrayList<>();
        for (int s = 0; s < 10; s++) {
            UUID merchant = insertMerchant("TEN" + s);
            UUID store = openStore(merchant, "TEN" + s);
            String[] codes = new String[10];
            for (int i = 0; i < 10; i++) {
                codes[i] = "SKU" + i;
                UUID p = product(store, "P" + s + i, "ACTIVE", null);
                image(p, "https://img.test/" + s + i, 1);
                sku(store, p, codes[i], "ACTIVE");
            }
            ten.add(items(merchant, store, codes));
        }
        assertThat(statements(ten.get(0))).isEqualTo(4);
        assertThat(statements(ten.toArray(GetCartItemsCmd.StoreItems[]::new))).isEqualTo(4);
        assertThat(read(ten.toArray(GetCartItemsCmd.StoreItems[]::new))).allSatisfy(s ->
                assertThat(s.skus()).hasSize(10).allMatch(CartItemsDto.Item::found));
    }

    @Test
    @DisplayName("query plans (after ANALYZE, seq scans off): the SKU pairs, the images and the business hours by their indexes")
    void plans() {
        for (int i = 0; i < 300; i++) {
            UUID p = product(storeA, "P" + i, "ACTIVE", null);
            sku(storeA, p, "S" + i, "ACTIVE");
            image(p, "https://img.test/" + i, 1);
        }
        for (String table : List.of("product_skus", "store_products", "product_images", "store_business_hours")) {
            jdbc.execute("ANALYZE " + table);
        }
        String plan = tx.execute(s -> {
            jdbc.execute("SET LOCAL enable_seqscan = off");
            List<String> lines = jdbc.query((Connection c) -> {
                PreparedStatement ps = c.prepareStatement("EXPLAIN " + StoreProductPersistenceAdapter.CART_ITEM_ROWS);
                ps.setArray(1, c.createArrayOf("uuid", new Object[]{storeA, storeB}));
                ps.setArray(2, c.createArrayOf("text", new Object[]{"S1", "S2"}));
                return ps;
            }, (ResultSet rs, int i) -> rs.getString(1));
            lines.addAll(jdbc.queryForList("EXPLAIN SELECT * FROM store_business_hours WHERE store_id = '" + storeA + "'",
                    String.class));
            return String.join("\n", lines);
        });
        assertThat(plan).contains("uk_product_skus_store_sku", "idx_product_images_product", "idx_store_business_hours_store")
                .doesNotContain("Seq Scan");
    }

    @ParameterizedTest(name = "a lock on {0}")
    @ValueSource(strings = {"stores", "product_skus"})
    @DisplayName("a blocked query, Hibernate's or JDBC's, is cut off within about 2 s, and the next reads work")
    void deadline(String table) {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> holding().executeWithoutResult(s -> {
            jdbc.execute("LOCK TABLE " + table + " IN ACCESS EXCLUSIVE MODE");
            locked.countDown();
            Concurrency.await(release);
        }));
        try {
            Concurrency.await(locked);
            long start = System.nanoTime();
            assertThatThrownBy(() -> read(items(merchantA, storeA, "X"))).isNotInstanceOf(CartItemsBusyException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(4));
        } finally {
            release.countDown();
        }
        holder.join();
        for (int i = 0; i < 5; i++) {
            assertThat(read(items(merchantA, storeA, "X"))).hasSize(1);
        }
    }

    @Test
    @DisplayName("4 reads hang in the database: the 5th is busy after its short wait and takes no connection")
    void fifthIsBusy() throws Exception {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService readers = Executors.newFixedThreadPool(4);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> holding().executeWithoutResult(s -> {
            jdbc.execute("LOCK TABLE stores IN ACCESS EXCLUSIVE MODE");
            locked.countDown();
            Concurrency.await(release);
        }));
        try {
            Concurrency.await(locked);
            List<CompletableFuture<List<CartItemsDto.StoreItems>>> hanging = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                hanging.add(CompletableFuture.supplyAsync(() -> read(items(merchantA, storeA, "X")), readers));
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            while (pool.getHikariPoolMXBean().getActiveConnections() < 5 && System.nanoTime() < deadline) {
                Concurrency.sleep(10);
            }
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).as("the lock and 4 reads").isEqualTo(5);

            assertThatThrownBy(() -> read(items(merchantA, storeA, "X"))).isInstanceOf(CartItemsBusyException.class);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(5);
            release.countDown();
            for (CompletableFuture<List<CartItemsDto.StoreItems>> read : hanging) {
                assertThat(read.join()).hasSize(1);
            }
        } finally {
            release.countDown();
            readers.shutdown();
        }
        holder.join();
    }

    @Test
    @DisplayName("2 order quotes hang in the database: the 3rd is busy without a connection, a cart read still runs; "
            + "a hanging quote is cut off within about 2 s and its permit comes back")
    void thirdQuoteIsBusy() throws Exception {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        GetOrderQuoteCmd quote = GetOrderQuoteCmd.builder().merchantId(MerchantId.of(merchantA)).storeId(StoreId.of(storeA))
                .skus(List.of("X")).build();
        orderQuote.get(quote); // warm: the first read's preparation would eat into the 2 s of the hanging ones
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> holding().executeWithoutResult(s -> {
            // the quote reads it; a cart with only impossible codes does not
            jdbc.execute("LOCK TABLE product_skus IN ACCESS EXCLUSIVE MODE");
            locked.countDown();
            Concurrency.await(release);
        }));
        try {
            Concurrency.await(locked);
            long start = System.nanoTime();
            List<CompletableFuture<OrderQuoteDto>> hanging = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                hanging.add(CompletableFuture.supplyAsync(() -> orderQuote.get(quote), callers));
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            while (pool.getHikariPoolMXBean().getActiveConnections() < 3 && System.nanoTime() < deadline) {
                Concurrency.sleep(10);
            }
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).as("the lock and 2 quotes").isEqualTo(3);

            assertThatThrownBy(() -> orderQuote.get(quote)).isInstanceOf(OrderQuoteBusyException.class);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(3);
            assertThat(read(items(merchantA, storeA, " "))).as("quotes and carts have their own permits").hasSize(1);

            for (CompletableFuture<OrderQuoteDto> cut : hanging) {
                assertThatThrownBy(cut::join).hasRootCauseInstanceOf(java.sql.SQLException.class);
            }
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(4));
        } finally {
            release.countDown();
            callers.shutdown();
        }
        holder.join();
        for (int i = 0; i < 3; i++) {
            assertThat(orderQuote.get(quote).skus()).hasSize(1);
        }
    }
}
