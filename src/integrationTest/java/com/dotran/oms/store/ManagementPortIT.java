package com.dotran.oms.store;

import com.dotran.oms.store.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real two-port wiring, which MockMvc cannot build (a deliberate departure from sa-testing-strategy rule 8: random
 * ports): the whole application on a random main port and a random management port. Spring Boot applies the parent's
 * security filter chain to the management context, so on the management port an unknown path is 401 (not 404). The paths
 * the chain leaves open (the storefront's reads) are 404 there: that context has none of the application's controllers.
 * {@code /internal} needs a service token, so without one it is 401 on both ports. The issuer and JWK URIs are dummies: no well-formed token is sent (it would make the service
 * fetch keys, a 503), so nothing is fetched. Flyway has its own connection settings here: without them it would migrate
 * the developer's local database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.flyway.schemas=store",
        "spring.flyway.default-schema=store",
        "AWS_S3_STORE_PRODUCT_BUCKET=it-store-products",
        "OMS_SECURITY_ISSUER_URI=http://idp.invalid/realms/oms",
        "OMS_SECURITY_JWK_SET_URI=http://idp.invalid/realms/oms/certs"
})
@DisplayName("Management port (real servers)")
class ManagementPortIT {

    private static final String STORE = "/merchants/00000000-0000-0000-0000-00000000a001"
            + "/stores/00000000-0000-0000-0000-00000000b001";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresIT::storeUrl);
        registry.add("spring.datasource.username", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.datasource.password", () -> PostgresIT.postgres().getPassword());
        registry.add("spring.flyway.url", PostgresIT::storeUrl);
        registry.add("spring.flyway.user", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.flyway.password", () -> PostgresIT.postgres().getPassword());
    }

    @LocalServerPort
    private int serverPort;
    @LocalManagementPort
    private int managementPort;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private HttpResponse<String> send(int port, String method, String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .method(method, method.equals("GET") ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString("{\"skus\": []}"));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private int status(int port, String path) throws Exception {
        return send(port, "GET", path, null).statusCode();
    }

    @Test
    @DisplayName("management port: health (no details) and the refusal metrics 200; anything else 401, also a garbage token")
    void managementPort() throws Exception {
        assertThat(managementPort).isNotEqualTo(serverPort);
        HttpResponse<String> health = send(managementPort, "GET", "/actuator/health", null);
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).isEqualTo("{\"status\":\"UP\"}");
        for (String metric : new String[]{"", "/store.security.denied", "/store.access.denied", "/store.member.busy",
                "/store.cart_items.refused", "/store.order_quote.refused", "/store.schedule.unreadable",
                "/security.jwks.fetch.failures"}) {
            assertThat(status(managementPort, "/actuator/metrics" + metric)).as(metric).isEqualTo(200);
        }
        for (String path : new String[]{"/nope", "/actuator", "/actuator/env", "/actuator/heapdump"}) {
            assertThat(status(managementPort, path)).as(path).isEqualTo(401);
        }
        assertThat(send(managementPort, "GET", "/actuator/health", "Bearer garbage").statusCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("an anonymous read works on the main port and does not exist on the management port; /internal is 401 on both")
    void noApplicationOnTheManagementPort() throws Exception {
        String quote = "/internal/v1/store" + STORE + "/order-quote";
        String search = "/v1/store" + STORE + "/products/search";
        // main port: the controller answers (an unknown merchant), with the service's error body
        assertThat(send(serverPort, "GET", search, null).body()).contains("Merchant not found");

        HttpResponse<String> managementSearch = send(managementPort, "GET", search, null);
        assertThat(managementSearch.statusCode()).isEqualTo(404);
        assertThat(managementSearch.body()).doesNotContain("Merchant not found");
        // /internal needs a service token on both ports
        for (int port : new int[]{serverPort, managementPort}) {
            assertThat(send(port, "POST", quote, null).statusCode()).isEqualTo(401);
            assertThat(send(port, "POST", quote, "Bearer garbage").statusCode()).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("main port: actuator 401 exactly")
    void mainPort() throws Exception {
        assertThat(status(serverPort, "/actuator/health")).isEqualTo(401);
        assertThat(status(serverPort, "/actuator/metrics")).isEqualTo(401);
    }
}
