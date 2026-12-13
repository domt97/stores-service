package com.dotran.oms.store.member;

import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The whole application: every handler has an entry in the expected access table below, so a new endpoint without a
 * decided access fails here; the new member endpoints answer per the table (401 without a token, 404 to a non-member,
 * 403 to a non-admin). That the existing seller endpoints answer 404 to a non-member is stores PR B (enforce).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.flyway.schemas=store",
        "spring.flyway.default-schema=store",
        "AWS_S3_STORE_PRODUCT_BUCKET=it-store-products",
        "OMS_SECURITY_ISSUER_URI=http://idp.test/realms/oms",
        "OMS_SECURITY_JWK_SET_URI=http://idp.test/realms/oms/certs"
})
@AutoConfigureMockMvc
@DisplayName("Endpoint access matrix")
class EndpointAccessMatrixIT {

    /** How each endpoint is reached in A1. */
    enum Access {
        /** Existing endpoint, /v1 OPTIONAL until stores PR B. */
        OPTIONAL,
        /** Needs a user token in every mode. */
        AUTHENTICATED,
        /** platform-admin from an oms-admin token. */
        ADMIN,
        /** /internal, OPEN until step 14. */
        INTERNAL
    }

    private static final Map<String, Access> EXPECTED = new TreeMap<>(Map.ofEntries(
            Map.entry("POST /internal/v1/store/merchants/{merchantId}/stores/{storeId}/order-quote", Access.INTERNAL),
            Map.entry("POST /v1/store/merchants", Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores", Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores/{storeId}", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/availability", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/availability/{storeAvailabilityId}/cancel",
                    Access.OPTIONAL),
            Map.entry("PUT /v1/store/merchants/{merchantId}/stores/{storeId}/business-hours", Access.OPTIONAL),
            Map.entry("PUT /v1/store/merchants/{merchantId}/stores/{storeId}/close", Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores/{storeId}/collections", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/collections", Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}/add-products",
                    Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}/products",
                    Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}/remove-products",
                    Access.OPTIONAL),
            Map.entry("PUT /v1/store/merchants/{merchantId}/stores/{storeId}/configs", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/products", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/products/import", Access.OPTIONAL),
            Map.entry("POST /v1/store/merchants/{merchantId}/stores/{storeId}/products/import-uploads", Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores/{storeId}/products/search", Access.OPTIONAL),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores/{storeId}/products/{productId}", Access.OPTIONAL),
            Map.entry("PUT /v1/store/merchants/{merchantId}/stores/{storeId}/products/{productId}", Access.OPTIONAL),
            Map.entry("PUT /v1/store/merchants/{merchantId}/stores/{storeId}/reopen", Access.OPTIONAL),
            Map.entry("GET /v1/store/me/memberships", Access.AUTHENTICATED),
            Map.entry("GET /v1/store/merchants/{merchantId}/stores", Access.AUTHENTICATED),
            Map.entry("POST /v1/store/merchants/{merchantId}/invitations", Access.AUTHENTICATED),
            Map.entry("GET /v1/store/merchants/{merchantId}/invitations", Access.AUTHENTICATED),
            Map.entry("POST /v1/store/merchants/{merchantId}/invitations/{invitationId}/revoke", Access.AUTHENTICATED),
            Map.entry("POST /v1/store/invitations/accept", Access.AUTHENTICATED),
            Map.entry("GET /v1/store/merchants/{merchantId}/members", Access.AUTHENTICATED),
            Map.entry("PUT /v1/store/merchants/{merchantId}/members/{memberId}", Access.AUTHENTICATED),
            Map.entry("POST /v1/store/merchants/{merchantId}/members/{memberId}/remove", Access.AUTHENTICATED),
            Map.entry("POST /v1/store/admin/merchants/{merchantId}/owner", Access.ADMIN),
            Map.entry("POST /v1/store/admin/merchant-members/republish", Access.ADMIN)));

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresIT::storeUrl);
        registry.add("spring.datasource.username", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.datasource.password", () -> PostgresIT.postgres().getPassword());
        registry.add("spring.flyway.url", PostgresIT::storeUrl);
        registry.add("spring.flyway.user", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.flyway.password", () -> PostgresIT.postgres().getPassword());
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping mappings;

    @Test
    @DisplayName("every handler of the application has exactly one decided access")
    void everyHandlerHasAnAccess() {
        TreeSet<String> actual = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            if (!e.getValue().getBeanType().getPackageName().startsWith("com.dotran.oms.store")) {
                continue; // springdoc, Boot's error controller
            }
            for (var method : e.getKey().getMethodsCondition().getMethods()) {
                for (String pattern : e.getKey().getPatternValues()) {
                    actual.add(method + " " + pattern);
                }
            }
        }
        assertThat(actual).containsExactlyInAnyOrderElementsOf(EXPECTED.keySet());
    }

    @Test
    @DisplayName("the new endpoints: 401 without a token; 404 to a non-member; 403 to a user on the admin paths")
    void newEndpoints() throws Exception {
        UUID merchant = UUID.randomUUID();
        jdbc.update("INSERT INTO merchants (id, code, name, status) VALUES (?, ?, 'x', 'ACTIVE') ON CONFLICT DO NOTHING",
                merchant, "M" + merchant.toString().substring(0, 8).toUpperCase().replace("-", ""));
        var user = jwt().jwt(j -> j.subject("kc-stranger").audience(List.of("oms-api")).claim("azp", "oms-gateway"));

        mvc.perform(get("/v1/store/me/memberships")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/store/merchants/{m}/stores", merchant)).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/store/me/memberships").with(user)).andExpect(status().isOk());
        mvc.perform(get("/v1/store/merchants/{m}/stores", merchant).with(user)).andExpect(status().isNotFound());
        mvc.perform(post("/v1/store/admin/merchant-members/republish").with(user)).andExpect(status().isForbidden());
        mvc.perform(post("/v1/store/admin/merchants/{m}/owner", merchant).with(user)
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"kc-x\"}"))
                .andExpect(status().isForbidden());
        var admin = jwt().jwt(j -> j.subject("kc-admin").audience(List.of("oms-api")).claim("azp", "oms-admin"))
                .authorities(new SimpleGrantedAuthority("ROLE_platform-admin"));
        mvc.perform(post("/v1/store/admin/merchants/{m}/owner", UUID.randomUUID()).with(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"kc-x\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("members (A3): 401 without a token, 404 to a stranger, 403 to STAFF, 200 to the OWNER")
    void members() throws Exception {
        UUID merchant = UUID.randomUUID();
        UUID staff = UUID.randomUUID();
        jdbc.update("INSERT INTO merchants (id, code, name, status) VALUES (?, ?, 'x', 'ACTIVE')", merchant,
                "E" + merchant.toString().substring(0, 8).toUpperCase());
        for (Object[] m : new Object[][]{{UUID.randomUUID(), "kc-owner3", "OWNER"}, {staff, "kc-staff3", "STAFF"}}) {
            jdbc.update("INSERT INTO merchant_members (id, merchant_id, user_id, role, status, version, created_at, "
                    + "updated_at, updated_by_user_id) VALUES (?, ?, ?, ?, 'ACTIVE', 0, now(), now(), ?)",
                    m[0], merchant, m[1], m[2], m[1]);
        }
        var owner = jwt().jwt(j -> j.subject("kc-owner3").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        var staffUser = jwt().jwt(j -> j.subject("kc-staff3").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        var stranger = jwt().jwt(j -> j.subject("kc-stranger").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        String body = "{\"role\":\"STAFF\",\"storeIds\":[],\"version\":0}";

        mvc.perform(get("/v1/store/merchants/{m}/members", merchant)).andExpect(status().isUnauthorized());
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", merchant, staff).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/store/merchants/{m}/members/{id}/remove", merchant, staff))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/store/merchants/{m}/members", merchant).with(stranger)).andExpect(status().isNotFound());
        mvc.perform(post("/v1/store/merchants/{m}/members/{id}/remove", merchant, staff).with(stranger))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/store/merchants/{m}/members", merchant).with(staffUser)).andExpect(status().isForbidden());
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", merchant, staff).with(staffUser)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(get("/v1/store/merchants/{m}/members", merchant).with(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
        assertThat(jdbc.queryForObject("SELECT version FROM merchant_members WHERE id = ?", Long.class, staff)).isZero();
    }

    @Test
    @DisplayName("invitations: 401 without a token, 404 to a non-member; the code reaches no log line, even at DEBUG")
    void invitations() throws Exception {
        UUID merchant = UUID.randomUUID();
        jdbc.update("INSERT INTO merchants (id, code, name, status) VALUES (?, ?, 'x', 'ACTIVE')", merchant,
                "I" + merchant.toString().substring(0, 8).toUpperCase());
        jdbc.update("INSERT INTO merchant_members (id, merchant_id, user_id, role, status, version, created_at, "
                + "updated_at, updated_by_user_id) VALUES (?, ?, 'kc-owner', 'OWNER', 'ACTIVE', 0, now(), now(), "
                + "'kc-owner')", UUID.randomUUID(), merchant);
        var owner = jwt().jwt(j -> j.subject("kc-owner").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        var stranger = jwt().jwt(j -> j.subject("kc-stranger").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        String body = "{\"role\":\"STAFF\",\"storeIds\":[]}";

        mvc.perform(get("/v1/store/merchants/{m}/invitations", merchant)).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/store/merchants/{m}/invitations", merchant).with(stranger)).andExpect(status().isNotFound());

        ch.qos.logback.classic.Logger root = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ch.qos.logback.classic.Logger web = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger("org.springframework.web");
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
                new ch.qos.logback.core.read.ListAppender<>();
        ch.qos.logback.classic.Level before = web.getLevel();
        logs.start();
        root.addAppender(logs);
        web.setLevel(ch.qos.logback.classic.Level.DEBUG);
        String code;
        try {
            var result = mvc.perform(post("/v1/store/merchants/{m}/invitations", merchant).with(owner)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated()).andReturn();
            code = com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.code");
        } finally {
            web.setLevel(before);
            root.detachAppender(logs);
        }
        assertThat(code).hasSize(43);
        assertThat(logs.list).as("Spring MVC logged the response object at DEBUG")
                .anyMatch(e -> e.getFormattedMessage().startsWith("Writing [") && e.getFormattedMessage().contains("redacted"));
        assertThat(logs.list).noneMatch(e -> e.getFormattedMessage().contains(code));
        // accept with the code: the request object is logged at DEBUG ("Read ... to [...]") — redacted; malformed bodies
        // holding a code (quoted, or unquoted: Jackson quotes the bad token) reach no log line (application.yaml keeps
        // HandlerMethod and ExceptionHandlerExceptionResolver at INFO)
        var hoa = jwt().jwt(j -> j.subject("kc-hoa").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        String fakeCode = "Z".repeat(43);
        logs.list.clear();
        root.addAppender(logs);
        web.setLevel(ch.qos.logback.classic.Level.DEBUG);
        try {
            mvc.perform(post("/v1/store/invitations/accept").with(hoa).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"" + code + "\"}")).andExpect(status().isOk());
            mvc.perform(post("/v1/store/invitations/accept").with(hoa).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"" + fakeCode + "\", broken")).andExpect(status().isBadRequest());
            mvc.perform(post("/v1/store/invitations/accept").with(hoa).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":" + fakeCode + "}")).andExpect(status().isBadRequest());

        } finally {
            web.setLevel(before);
            root.detachAppender(logs);
        }
        assertThat(logs.list).as("the request object was logged, redacted")
                .anyMatch(e -> e.getFormattedMessage().startsWith("Read ") && e.getFormattedMessage().contains("redacted"));
        assertThat(logs.list).as("Spring MVC DEBUG lines were captured for the accept calls (positive control)")
                .filteredOn(e -> e.getFormattedMessage().contains("InvitationAcceptController#accept")).hasSizeGreaterThan(2);
        assertThat(logs.list).noneMatch(e -> e.getFormattedMessage().contains(code)
                || e.getFormattedMessage().contains(fakeCode));
        mvc.perform(post("/v1/store/invitations/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("the exact GET …/stores rule leaves create-store and store detail open without a token (optional mode)")
    void neighboursOfTheStoresRuleStayOpen() throws Exception {
        UUID merchant = UUID.randomUUID();
        // create store: reaches validation (400), not the security chain (401)
        mvc.perform(post("/v1/store/merchants/{m}/stores", merchant).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        // store detail: reaches the use case (404 for an unknown store), not 401
        mvc.perform(get("/v1/store/merchants/{m}/stores/{s}", merchant, UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }
}
