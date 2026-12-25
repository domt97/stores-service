package com.dotran.oms.store.infrastructure.security;

import com.dotran.oms.core.security.OmsSecurityProperties;
import com.dotran.oms.store.application.config.CartItemsLimits;
import com.dotran.oms.store.application.config.OrderQuoteLimits;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The committed security settings (application.yaml), checked in {@code ./gradlew test} because the integration job is
 * not a required check: a typo here could open the admin paths. /v1 and
 * /internal ENFORCE.
 */
@DisplayName("oms.security in application.yaml")
class SecurityConfigPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    private OmsSecurityProperties bind(String... extra) {
        OmsSecurityProperties[] props = new OmsSecurityProperties[1];
        runner.withPropertyValues(extra).run(context -> props[0] =
                Binder.get(context.getEnvironment()).bind("oms.security", OmsSecurityProperties.class).get());
        return props[0];
    }

    @Test
    @DisplayName("modes, the authenticated paths and the admin role path with client oms-admin")
    void committedSettings() {
        OmsSecurityProperties p = bind("OMS_SECURITY_ISSUER_URI=http://idp/realms/oms",
                "OMS_SECURITY_JWK_SET_URI=http://idp/realms/oms/certs");

        assertThat(p.getV1Mode()).isEqualTo(OmsSecurityProperties.V1Mode.ENFORCE);
        // exactly what oms-gateway opens without a session: their use cases check no membership
        assertThat(p.getAnonymousPaths()).containsExactlyInAnyOrder(
                "GET /v1/store/merchants/*/stores/*", "GET /v1/store/merchants/*/stores/*/products/search",
                "GET /v1/store/merchants/*/stores/*/products/*");
        assertThat(p.getInternalMode()).isEqualTo(OmsSecurityProperties.InternalMode.ENFORCE);
        assertThat(p.getAuthenticatedPaths()).containsExactlyInAnyOrder(
                "/v1/store/me/**", "GET /v1/store/merchants/*/stores", "/v1/store/merchants/*/invitations/**",
                "/v1/store/merchants/*/members/**",
                "/v1/store/invitations/**", "/v1/store/admin/**");
        assertThat(p.getRolePaths()).singleElement().satisfies(r -> {
            assertThat(r.getPattern()).isEqualTo("/v1/store/admin/**");
            assertThat(r.getRole()).isEqualTo("platform-admin");
            assertThat(r.getClient()).isEqualTo("oms-admin");
            assertThat(r.getMethod()).isNull();
        });
        assertThat(p.isPublicDocs()).isFalse();
        p.validate();
    }

    @Test
    @DisplayName("localdev: the local Keycloak and public API docs")
    void localdev() {
        OmsSecurityProperties p = bind("spring.profiles.active=localdev");

        assertThat(p.getIssuerUri()).isEqualTo("http://localhost:8180/realms/oms");
        assertThat(p.getJwkSetUri()).isEqualTo("http://localhost:8180/realms/oms/protocol/openid-connect/certs");
        assertThat(p.isPublicDocs()).isTrue();
        p.validate();
    }

    @Test
    @DisplayName("who may call which /internal path: the order quote order-service and ops, the cart's items cart-service only")
    void internalAccess() {
        runner.run(context -> {
            InternalAccess access = Binder.get(context.getEnvironment()).bind("app.security", InternalAccess.class).get();
            assertThat(access.getInternalAccess()).extracting(InternalAccess.Entry::getPath, InternalAccess.Entry::getClients)
                    .containsExactly(
                            tuple("POST /internal/v1/store/merchants/*/stores/*/order-quote", List.of("order-service", "ops")),
                            tuple("POST /internal/v1/store/cart-items", List.of("cart-service")));
            assertThat(access.rules()).hasSize(2);
        });
    }

    @Test
    @DisplayName("cart reads: 4 at once, 200 ms wait; more than 4 permits or a wait above 1 s stops the startup")
    void cartItemsLimits() {
        runner.run(context -> {
            CartItemsLimits limits = Binder.get(context.getEnvironment()).bind("app.cart-items", CartItemsLimits.class).get();
            assertThat(limits.getPermits()).isEqualTo(4);
            assertThat(limits.getPermitWait()).isEqualTo(Duration.ofMillis(200));
        });
        ApplicationContextRunner limited = new ApplicationContextRunner().withUserConfiguration(LimitsConfig.class);
        limited.run(context -> assertThat(context).hasNotFailed());
        limited.withPropertyValues("app.cart-items.permit-wait=0ms", "app.cart-items.permits=1")
                .run(context -> assertThat(context).hasNotFailed());
        for (String wrong : List.of("permits=5", "permits=0", "permit-wait=1001ms", "permit-wait=-1ms")) {
            limited.withPropertyValues("app.cart-items." + wrong).run(context -> assertThat(context).as(wrong).hasFailed());
        }
    }

    @Test
    @DisplayName("order quotes: 2 at once, 400 ms wait; more than 2 permits or a wait above 500 ms stops the startup")
    void orderQuoteLimits() {
        runner.run(context -> {
            OrderQuoteLimits limits = Binder.get(context.getEnvironment()).bind("app.order-quote", OrderQuoteLimits.class).get();
            assertThat(limits.getPermits()).isEqualTo(2);
            assertThat(limits.getPermitWait()).isEqualTo(Duration.ofMillis(400));
            assertThat(context.getEnvironment().getProperty("spring.datasource.hikari.maximum-pool-size"))
                    .as("4 imports, 4 cart reads, 2 quotes and 2 for the rest").isEqualTo("12");
        });
        ApplicationContextRunner limited = new ApplicationContextRunner().withUserConfiguration(LimitsConfig.class);
        limited.withPropertyValues("app.order-quote.permit-wait=500ms", "app.order-quote.permits=1")
                .run(context -> assertThat(context).hasNotFailed());
        for (String wrong : List.of("permits=3", "permits=0", "permit-wait=501ms", "permit-wait=-1ms")) {
            limited.withPropertyValues("app.order-quote." + wrong).run(context -> assertThat(context).as(wrong).hasFailed());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties
    @Import({CartItemsLimits.class, OrderQuoteLimits.class})
    static class LimitsConfig {
    }

    @Test
    @DisplayName("the emergency switch: the environment variable OMS_SECURITY_INTERNALMODE turns the check off")
    void emergencySwitch() {
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new SystemEnvironmentPropertySource("test-" + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        Map.of("OMS_SECURITY_INTERNALMODE", "OPEN")))).run(context -> assertThat(
                Binder.get(context.getEnvironment()).bind("oms.security.internal-mode",
                        OmsSecurityProperties.InternalMode.class).get()).isEqualTo(OmsSecurityProperties.InternalMode.OPEN));
    }

    @Test
    @DisplayName("a wrong client list stops the startup and names the path or the setting")
    void wrongAccess() {
        String path = "POST /internal/v1/store/cart-items";
        assertThatIllegalStateException().isThrownBy(access()::rules).withMessageContaining("at least one entry");
        for (List<String> clients : Arrays.asList(null, List.<String>of(), List.of("ops", " "))) {
            assertThatIllegalStateException().isThrownBy(access(entry(path, clients))::rules).withMessageContaining(path);
        }
        for (String wrong : Arrays.asList(null, "", "/internal/v1/store/cart-items", "POTS /internal/v1/store/cart-items",
                "post /internal/v1/store/cart-items", "POST /v1/store/cart-items", "POST /internal/**",
                "POST  /internal/v1/store/cart-items", "POST /internal/v1/store/cart-items ")) {
            assertThatIllegalStateException().as(String.valueOf(wrong))
                    .isThrownBy(access(entry(wrong, List.of("ops")))::rules).withMessageContaining("must be");
        }
        assertThatIllegalStateException()
                .isThrownBy(access(entry(path, List.of("ops")), entry(path, List.of("cart-service")))::rules)
                .withMessageContaining("twice");
    }

    @Test
    @DisplayName("the former app.security.internal-clients stops the startup, unless it is blank")
    void formerSetting() {
        InternalAccess access = access(entry("POST /internal/v1/store/cart-items", List.of("cart-service")));
        access.setInternalClients(List.of("order-service"));
        assertThatIllegalStateException().isThrownBy(access::rules)
                .withMessageContaining("app.security.internal-clients is no longer read");
        for (List<String> blank : List.of(List.<String>of(), List.of(" "))) {
            access.setInternalClients(blank);
            assertThat(access.rules()).hasSize(1);
        }
    }

    private static InternalAccess access(InternalAccess.Entry... entries) {
        InternalAccess access = new InternalAccess();
        access.setInternalAccess(List.of(entries));
        return access;
    }

    private static InternalAccess.Entry entry(String path, List<String> clients) {
        InternalAccess.Entry entry = new InternalAccess.Entry();
        entry.setPath(path);
        entry.setClients(clients);
        return entry;
    }
}
