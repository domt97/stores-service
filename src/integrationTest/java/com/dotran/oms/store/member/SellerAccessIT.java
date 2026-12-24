package com.dotran.oms.store.member;

import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static com.dotran.oms.store.member.EndpointAccessMatrixIT.Access.EDITOR_OF_STORE;
import static com.dotran.oms.store.member.EndpointAccessMatrixIT.Access.MEMBER;
import static com.dotran.oms.store.member.EndpointAccessMatrixIT.Access.MEMBER_OF_STORE;
import static com.dotran.oms.store.member.EndpointAccessMatrixIT.Access.OWNER_ONLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

/** Who may use each seller endpoint (BR-USR-06), refused and allowed, through the whole application. */
@DisplayName("Seller endpoints: who may use them")
class SellerAccessIT extends SellerApplicationIT {

    @Autowired private MeterRegistry registry;

    private static final String NO_MERCHANT = "404 Merchant not found";
    private static final String NO_STORE = "404 Store not found";

    static Stream<Endpoint> editor() {
        return EDITOR.stream();
    }

    static Stream<Endpoint> holder() {
        return HOLDER.stream();
    }

    private static String answer(MockHttpServletResponse r) throws Exception {
        return r.getStatus() == 404 ? "404 " + JsonPath.read(r.getContentAsString(), "$.error") : "" + r.getStatus();
    }

    /** Every refusal of {@code expected} (user → answer), then: no table changed, nothing published, S3 untouched. */
    private void refused(Endpoint e, Map<String, String> expected) throws Exception {
        if (e.prepare() != null) {
            jdbc.update(e.prepare(), store);
        }
        Endpoint prepared = e.prepare(null);
        wal.changes();
        Map<String, String> before = content();
        List<String> wrong = new ArrayList<>();
        assertThat(call(prepared, null).getStatus()).as("no token").isEqualTo(401);
        for (Map.Entry<String, String> x : expected.entrySet()) {
            String actual = answer(call(prepared, x.getKey()));
            if (!actual.equals(x.getValue())) {
                wrong.add(x.getKey() + ": " + actual + ", expected " + x.getValue());
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
        verifyNoInteractions(reader, signer);
    }

    @Test
    @DisplayName("the endpoints of these tests are exactly those the access table gives to members")
    void complete() {
        assertThat(EDITOR).extracting(Endpoint::handler)
                .containsExactlyInAnyOrderElementsOf(EndpointAccessMatrixIT.handlers(EDITOR_OF_STORE));
        assertThat(HOLDER).extracting(Endpoint::handler)
                .containsExactlyInAnyOrderElementsOf(EndpointAccessMatrixIT.handlers(MEMBER_OF_STORE));
        assertThat(EndpointAccessMatrixIT.handlers(OWNER_ONLY)).containsExactly(CREATE_STORE.handler());
        assertThat(EndpointAccessMatrixIT.handlers(MEMBER)).containsExactly(GET_MERCHANT.handler());
    }

    @ParameterizedTest
    @MethodSource("editor")
    @DisplayName("store and catalog writes: refused to everyone but the OWNER and a MANAGER of the store; nothing written")
    void editorRefusals(Endpoint e) throws Exception {
        refused(e, Map.of(STRANGER, NO_MERCHANT, REMOVED, NO_MERCHANT, MANAGER_ELSEWHERE, NO_STORE,
                STAFF_ELSEWHERE, NO_STORE, STAFF, "403"));
        Map<String, String> before = content();
        assertThat(answer(call(e.prepare(null), OWNER, foreignStore))).as("another merchant's store").isEqualTo(NO_STORE);
        assertThat(content()).isEqualTo(before);
        assertThat(published()).isZero();
    }

    @ParameterizedTest
    @MethodSource("editor")
    @DisplayName("store and catalog writes: a MANAGER of the store succeeds")
    void managerAllowed(Endpoint e) throws Exception {
        MockHttpServletResponse response = call(e, MANAGER);
        assertThat(response.getStatus()).as(response.getContentAsString()).isBetween(200, 299);
        if (e == IMPORT) {
            assertThat((String) JsonPath.read(response.getContentAsString(), "$.status")).isEqualTo("SUCCESS");
        }
    }

    @ParameterizedTest
    @MethodSource("editor")
    @DisplayName("store and catalog writes: the OWNER succeeds, without any store row of its own")
    void ownerAllowed(Endpoint e) throws Exception {
        MockHttpServletResponse response = call(e, OWNER);
        assertThat(response.getStatus()).as(response.getContentAsString()).isBetween(200, 299);
    }

    @ParameterizedTest
    @MethodSource("holder")
    @DisplayName("collection reads: every role that holds the store, nobody else")
    void holderReads(Endpoint e) throws Exception {
        refused(e, Map.of(STRANGER, NO_MERCHANT, REMOVED, NO_MERCHANT, MANAGER_ELSEWHERE, NO_STORE,
                STAFF_ELSEWHERE, NO_STORE));
        for (String user : List.of(OWNER, MANAGER, STAFF)) {
            assertThat(call(e, user).getStatus()).as(user).isEqualTo(200);
        }
        assertThat(answer(call(e, OWNER, foreignStore))).as("another merchant's store").isEqualTo(NO_STORE);
    }

    @Test
    @DisplayName("create store: only the OWNER")
    void createStore() throws Exception {
        refused(CREATE_STORE, Map.of(STRANGER, NO_MERCHANT, REMOVED, NO_MERCHANT, MANAGER, "403", STAFF, "403"));

        assertThat(call(CREATE_STORE, OWNER).getStatus()).isEqualTo(201);
        assertThat(jdbc.queryForMap("SELECT merchant_id, owner_id FROM stores WHERE code = 'NEW1'"))
                .containsEntry("merchant_id", merchant).containsEntry("owner_id", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"6f1c5a54-6f0e-4a55-9d5c-0a4b9f0e1d2c\"", "\"not-a-uuid\"", "42", "{\"id\": 1}", "null"})
    @DisplayName("create store with an ownerId, as older clients send it: ignored whatever it is, answered null, stored NULL")
    void sentOwnerIdIsIgnored(String ownerId) throws Exception {
        String stores = "/v1/store/merchants/" + merchant + "/stores";
        String created = ok(OWNER, HttpMethod.POST, stores, store("WEB1", ownerId));

        assertThat((Object) JsonPath.read(created, "$.ownerId")).isNull();
        String detail = ok(null, HttpMethod.GET, stores + "/" + JsonPath.read(created, "$.id"), null);
        assertThat((Object) JsonPath.read(detail, "$.ownerId")).isNull();
        assertThat(jdbc.queryForObject("SELECT count(owner_id) FROM stores", Integer.class)).isZero();
    }

    @Test
    @DisplayName("the merchant's details: any member, also one without this store; everyone else 404")
    void merchantDetails() throws Exception {
        refused(GET_MERCHANT, Map.of(STRANGER, NO_MERCHANT, REMOVED, NO_MERCHANT));
        for (String user : List.of(OWNER, MANAGER, STAFF, MANAGER_ELSEWHERE, STAFF_ELSEWHERE)) {
            assertThat(call(GET_MERCHANT, user).getStatus()).as(user).isEqualTo(200);
        }
    }

    /** Every refusal counter by {@code name{reason}}. The registry lives as long as the shared context: compare. */
    private Map<String, Double> counters() {
        Map<String, Double> counts = new TreeMap<>();
        for (String name : List.of("store.security.denied", "store.access.denied", "store.member.busy",
                "store.merchant.limit_reached")) {
            registry.get(name).counters().forEach(c -> counts.put(name + c.getId().getTags(), c.count()));
        }
        return counts;
    }

    private void countsOnly(String counter, int status, ThrowingSupplier<MockHttpServletResponse> call) throws Throwable {
        Map<String, Double> expected = counters();
        assertThat(expected).containsKey(counter);
        expected.merge(counter, 1.0, Double::sum);
        assertThat(call.get().getStatus()).isEqualTo(status);
        assertThat(counters()).isEqualTo(expected);
    }

    @Test
    @DisplayName("each refusal raises exactly one counter; a 403 of the chain is not also one of the access check")
    void refusalsAreCounted() throws Throwable {
        countsOnly("store.access.denied[tag(reason=NOT_FOUND)]", 404, () -> call(CLOSE, STRANGER));
        countsOnly("store.access.denied[tag(reason=FORBIDDEN)]", 403, () -> call(CLOSE, STAFF));
        countsOnly("store.security.denied[tag(reason=MISSING_TOKEN)]", 401, () -> call(CLOSE, null));
        countsOnly("store.security.denied[tag(reason=FORBIDDEN)]", 403, () -> perform(OWNER, HttpMethod.POST,
                "/v1/store/admin/merchants/" + merchant + "/owner", "{\"userId\": \"kc-next\"}"));
        Map<String, Double> before = counters();
        assertThat(call(CLOSE, OWNER).getStatus()).isEqualTo(200);
        assertThat(counters()).isEqualTo(before);
    }

    @Test
    @DisplayName("the storefront's reads: 200 without a token; the store shows its contact data")
    void storefront() throws Exception {
        String path = "/v1/store/merchants/" + merchant + "/stores/";

        String detail = ok(null, HttpMethod.GET, path + store, null);
        assertThat(detail).contains("shop@example.com").contains("0901");
        ok(null, HttpMethod.GET, path + store + "/products/search", null);
        ok(null, HttpMethod.GET, path + store + "/products/" + product, null);
        assertThat(perform(null, HttpMethod.GET, path + foreignStore, null).getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("registration: 401 without a token and nothing stored; the signed-in user can use its merchant at once")
    void registration() throws Exception {
        String body = "{\"code\": \"COFFEE\", \"name\": \"Coffee\"}";
        Map<String, String> before = content();
        assertThat(perform(null, HttpMethod.POST, "/v1/store/merchants", body).getStatus()).isEqualTo(401);
        assertThat(content()).isEqualTo(before);

        String id = JsonPath.read(ok("kc-new", HttpMethod.POST, "/v1/store/merchants", body), "$.id");
        ok("kc-new", HttpMethod.POST, "/v1/store/merchants/" + id + "/stores", store("C1"));
    }

    @Test
    @DisplayName("registration by an account with 5 merchants: 409 MERCHANT_LIMIT_REACHED, counted, nothing stored")
    void registrationBeyondTheLimit() throws Throwable {
        jdbc.update("INSERT INTO merchant_registration_counters (user_id, registered) VALUES ('kc-new', 5)");
        String body = "{\"code\": \"COFFEE\", \"name\": \"Coffee\"}";
        Map<String, String> before = content();

        countsOnly("store.merchant.limit_reached[]", 409, () -> perform("kc-new", HttpMethod.POST, "/v1/store/merchants", body));

        MockHttpServletResponse answer = perform("kc-new", HttpMethod.POST, "/v1/store/merchants", body);
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.code")).isEqualTo("MERCHANT_LIMIT_REACHED");
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.error"))
                .isEqualTo("You can register at most 5 merchants");
        assertThat(content()).isEqualTo(before);
    }
}
