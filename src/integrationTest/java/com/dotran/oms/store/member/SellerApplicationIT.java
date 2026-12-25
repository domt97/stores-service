package com.dotran.oms.store.member;

import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.store.application.impex.parser.StoreProductImportReader;
import com.dotran.oms.store.application.impex.product.ProductImageImportRow;
import com.dotran.oms.store.application.impex.product.ProductImportData;
import com.dotran.oms.store.application.impex.product.ProductImportRow;
import com.dotran.oms.store.application.impex.product.ProductSKUImportRow;
import com.dotran.oms.store.application.impex.upload.ImportUploadSigner;
import com.dotran.oms.store.application.impex.upload.SignedUpload;
import com.dotran.oms.store.support.PostgresIT;
import com.dotran.oms.store.support.WalSlot;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The whole application on Postgres, with one merchant, its members and one store that has a product, a collection and a
 * closure: every seller endpoint as a request that <b>would succeed</b>, so a refusal can only come from the access check.
 * Only S3 is mocked. The catalog is created through the API by the OWNER.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.flyway.schemas=store",
        "spring.flyway.default-schema=store",
        "AWS_S3_STORE_PRODUCT_BUCKET=it-store-products",
        "OMS_SECURITY_ISSUER_URI=http://idp.test/realms/oms",
        "OMS_SECURITY_JWK_SET_URI=http://idp.test/realms/oms/certs",
        // short, so that SellerWriteTimeoutIT can let an import run into it; above the 2 s lock wait
        "app.import.write-timeout=4s"
})
@AutoConfigureMockMvc
abstract class SellerApplicationIT {

    static final String OWNER = "kc-owner";
    static final String MANAGER = "kc-manager";
    static final String STAFF = "kc-staff";
    static final String MANAGER_ELSEWHERE = "kc-manager-elsewhere";
    static final String STAFF_ELSEWHERE = "kc-staff-elsewhere";
    static final String REMOVED = "kc-removed";
    /** The OWNER of another merchant. */
    static final String STRANGER = "kc-stranger";

    /** One seller endpoint: {@code method path}, a body that is valid, and SQL that makes the call possible. */
    record Endpoint(String handler, String query, String body, String prepare) {

        static Endpoint of(String handler) {
            return new Endpoint(handler, "", null, null);
        }

        Endpoint body(String json) {
            return new Endpoint(handler, query, json, prepare);
        }

        Endpoint query(String value) {
            return new Endpoint(handler, value, body, prepare);
        }

        Endpoint prepare(String sql) {
            return new Endpoint(handler, query, body, sql);
        }

        @Override
        public String toString() {
            return handler;
        }
    }

    private static final String M = "/v1/store/merchants/{merchantId}";
    private static final String S = M + "/stores/{storeId}";
    private static final String PRODUCT = """
            {"name": "Tea", "skus": [{"sku": "%s", "name": "L", "price": 35000, "currency": "VND"}],
             "images": [{"imageUrl": "https://img.test/tea.jpg", "displayOrder": 1}]}""";

    static final Endpoint CREATE_STORE = Endpoint.of("POST " + M + "/stores").body(store("NEW1"));
    static final Endpoint CLOSE = Endpoint.of("PUT " + S + "/close");
    static final Endpoint UPDATE_PRODUCT = Endpoint.of("PUT " + S + "/products/{productId}").body("""
            {"version": 0, "name": "Green tea", "status": "ACTIVE", "images": [],
             "skus": [{"sku": "TEA-L", "name": "L", "price": 36000, "currency": "VND", "status": "ACTIVE"}]}""");
    static final Endpoint REMOVE_PRODUCTS = Endpoint.of("POST " + S + "/collections/{collectionId}/remove-products")
            .query("?productIds={productId}");
    static final Endpoint IMPORT = Endpoint.of("POST " + S + "/products/import").body("{\"fileName\": \"tea.xlsx\"}");
    static final Endpoint IMPORT_UPLOAD = Endpoint.of("POST " + S + "/products/import-uploads")
            .body("{\"sizeBytes\": 1234}");

    /** OWNER, or a MANAGER of the store. */
    static final List<Endpoint> EDITOR = List.of(CLOSE,
            Endpoint.of("PUT " + S + "/reopen").prepare("UPDATE stores SET status = 'CLOSED' WHERE id = ?"),
            Endpoint.of("PUT " + S + "/configs").body("""
                    {"autoAcceptOrder": false, "allowPreOrder": false, "timeZone": "Asia/Ho_Chi_Minh", "currency": "VND",
                     "openingTime": "07:00", "closingTime": "21:00", "preparationTimeMinutes": 25}"""),
            Endpoint.of("PUT " + S + "/business-hours").body(hours("06:30")),
            Endpoint.of("POST " + S + "/availability").body(closure()),
            Endpoint.of("POST " + S + "/availability/{storeAvailabilityId}/cancel"),
            Endpoint.of("POST " + S + "/collections").body("{\"name\": \"Hot\", \"productIds\": []}"),
            Endpoint.of("POST " + S + "/collections/{collectionId}/add-products").query("?productIds={productId}")
                    .prepare("DELETE FROM product_collections WHERE collection_id IN "
                            + "(SELECT id FROM store_collections WHERE store_id = ?)"),
            REMOVE_PRODUCTS,
            Endpoint.of("POST " + S + "/products").body(PRODUCT.formatted("NEW-SKU")),
            UPDATE_PRODUCT, IMPORT, IMPORT_UPLOAD);

    /** Any member that holds the store. */
    static final List<Endpoint> HOLDER = List.of(
            Endpoint.of("GET " + S + "/collections"),
            Endpoint.of("GET " + S + "/collections/{collectionId}"),
            Endpoint.of("GET " + S + "/collections/{collectionId}/products"));

    static final Endpoint GET_MERCHANT = Endpoint.of("GET " + M);

    /** The endpoints that must lock the acting member's row: every write in a transaction. */
    static List<Endpoint> lockingWrites() {
        return Stream.concat(Stream.of(CREATE_STORE), EDITOR.stream().filter(e -> e != IMPORT_UPLOAD)).toList();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresIT::storeUrl);
        registry.add("spring.datasource.username", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.datasource.password", () -> PostgresIT.postgres().getPassword());
        registry.add("spring.flyway.url", PostgresIT::storeUrl);
        registry.add("spring.flyway.user", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.flyway.password", () -> PostgresIT.postgres().getPassword());
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockBean StoreProductImportReader reader;
    @MockBean ImportUploadSigner signer;

    WalSlot wal;
    UUID merchant;
    UUID store;
    UUID otherStore;
    UUID foreignStore;
    UUID product;
    UUID collection;
    UUID closure;
    final Map<String, UUID> memberIds = new TreeMap<>();

    @BeforeEach
    void seed() throws Exception {
        jdbc.execute("TRUNCATE TABLE merchant_registration_counters, merchants, merchant_members, merchant_member_stores, merchant_invitations, "
                + "merchant_invitation_stores, stores, store_addresses, store_configs, store_business_hours, "
                + "store_availability, store_products, product_skus, product_images, store_collections, "
                + "product_collections, outbox_events");
        when(reader.read(any(), any(), any())).thenReturn(importFile("IMP-1"));
        when(signer.sign(any(), any(), any(), anyLong(), any()))
                .thenReturn(new SignedUpload("http://s3.test/x", "PUT", Map.of(), Instant.now()));

        merchant = merchant("TEA");
        member(merchant, OWNER, "OWNER", "ACTIVE");
        UUID foreign = merchant("PHO");
        member(foreign, STRANGER, "OWNER", "ACTIVE");
        foreignStore = UUID.randomUUID();
        jdbc.update("INSERT INTO stores (id, merchant_id, name, code, status) VALUES (?, ?, 'Pho', 'PHO1', 'ACTIVE')",
                foreignStore, foreign);
        store = id(ok(OWNER, HttpMethod.POST, "/v1/store/merchants/" + merchant + "/stores", store("Q1")));
        otherStore = id(ok(OWNER, HttpMethod.POST, "/v1/store/merchants/" + merchant + "/stores", store("Q2")));
        String path = "/v1/store/merchants/" + merchant + "/stores/" + store;
        product = id(ok(OWNER, HttpMethod.POST, path + "/products", PRODUCT.formatted("TEA-L")));
        collection = id(ok(OWNER, HttpMethod.POST, path + "/collections",
                "{\"name\": \"Drinks\", \"productIds\": [\"" + product + "\"]}"));
        closure = id(ok(OWNER, HttpMethod.POST, path + "/availability", closure()));

        grant(member(merchant, MANAGER, "MANAGER", "ACTIVE"), store);
        grant(member(merchant, STAFF, "STAFF", "ACTIVE"), store);
        grant(member(merchant, MANAGER_ELSEWHERE, "MANAGER", "ACTIVE"), otherStore);
        grant(member(merchant, STAFF_ELSEWHERE, "STAFF", "ACTIVE"), otherStore);
        member(merchant, REMOVED, "MANAGER", "REMOVED");
        clearInvocations(reader, signer);
        wal = WalSlot.create(jdbc, "seller_it");
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
    }

    MockHttpServletResponse call(Endpoint e, String user) throws Exception {
        return call(e, user, store);
    }

    MockHttpServletResponse call(Endpoint e, String user, UUID inStore) throws Exception {
        if (e.prepare() != null) {
            jdbc.update(e.prepare(), store);
        }
        String[] parts = (e.handler() + e.query()).split(" ");
        String path = parts[1].replace("{merchantId}", merchant.toString()).replace("{storeId}", inStore.toString())
                .replace("{productId}", product.toString()).replace("{collectionId}", collection.toString())
                .replace("{storeAvailabilityId}", closure.toString());
        return perform(user, HttpMethod.valueOf(parts[0]), path, e.body());
    }

    /** {@code user} null = no token. */
    MockHttpServletResponse perform(String user, HttpMethod method, String path, String body) throws Exception {
        MockHttpServletRequestBuilder request = request(method, path);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        if (user != null) {
            request.with(jwt().jwt(j -> j.subject(user).audience(List.of("oms-api")).claim("azp", "oms-gateway")));
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    String ok(String user, HttpMethod method, String path, String body) throws Exception {
        MockHttpServletResponse response = perform(user, method, path, body);
        assertThat(response.getStatus()).as(method + " " + path + ": " + response.getContentAsString()).isBetween(200, 299);
        return response.getContentAsString();
    }

    /** The content of every table (not only the row counts: close, configs and PUT change no count). */
    Map<String, String> content() {
        Map<String, String> content = new TreeMap<>();
        for (String table : jdbc.queryForList("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = 'store' AND table_type = 'BASE TABLE'", String.class)) {
            content.put(table, jdbc.queryForObject("SELECT coalesce(md5(string_agg(t::text, ',' ORDER BY t::text)), '-') "
                    + "FROM store.\"" + table + "\" t", String.class));
        }
        assertThat(content).containsKeys("stores", "store_products", "merchant_members");
        return content;
    }

    long published() {
        return wal.changes().stream().filter(WalSlot.Change::isOutbox).count();
    }

    TransactionTemplate tx() {
        return new TransactionTemplate(transactions);
    }

    static ProductImportData importFile(String sku) {
        return importFile(sku, "VND");
    }

    static ProductImportData importFile(String sku, String currency) {
        return ProductImportData.builder()
                .products(List.of(ProductImportRow.builder().reference("R1").name("Imported").build()))
                .skus(List.of(ProductSKUImportRow.builder().productRef("R1").sku(SKU.of(sku)).name("L")
                        .price(new BigDecimal("20000")).currency(currency).build()))
                .images(List.of(ProductImageImportRow.builder().productRef("R1").imageUrl("https://img.test/i.jpg").build()))
                .build();
    }

    static String store(String code) {
        return store(code, null);
    }

    /** {@code ownerId}: the raw JSON value an older client still sends; null = not in the body. */
    static String store(String code, String ownerId) {
        return """
                {"code": "%s", "name": "Store", "email": "shop@example.com", "phone": "0901", %s
                 "address": {"addressLine1": "1 Le Loi", "city": "HCMC", "country": "VN", "phone": "0901"},
                 "config": {"timeZone": "Asia/Ho_Chi_Minh", "currency": "VND", "preparationTimeMinutes": 20},
                 "businessHours": %s}""".formatted(code, ownerId == null ? "" : "\"ownerId\": " + ownerId + ",",
                hours("07:00"));
    }

    private static String hours(String opening) {
        return Stream.of(DayOfWeek.values()).map(day -> "{\"dayOfWeek\": \"" + day + "\", \"openingTime\": \"" + opening
                + "\", \"closingTime\": \"22:00\", \"closed\": false}").collect(Collectors.joining(",", "[", "]"));
    }

    private static String closure() {
        return "{\"type\": \"HOLIDAY\", \"startTime\": \"2030-01-01T00:00:00Z\", \"endTime\": \"2030-01-02T00:00:00Z\"}";
    }

    private static UUID id(String json) {
        return UUID.fromString(JsonPath.read(json, "$.id"));
    }

    private UUID merchant(String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO merchants (id, code, name, status) VALUES (?, ?, ?, 'ACTIVE')", id, code, code);
        return id;
    }

    private UUID member(UUID merchantId, String user, String role, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO merchant_members (id, merchant_id, user_id, role, status, version, created_at, "
                + "updated_at, updated_by_user_id) VALUES (?, ?, ?, ?, ?, 0, now(), now(), ?)",
                id, merchantId, user, role, status, user);
        memberIds.put(user, id);
        return id;
    }

    private void grant(UUID member, UUID storeId) {
        jdbc.update("INSERT INTO merchant_member_stores (member_id, store_id, merchant_id) VALUES (?, ?, ?)", member,
                storeId, merchant);
    }
}
