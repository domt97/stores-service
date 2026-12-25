package com.dotran.oms.store.infrastructure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** That a wrong {@code app.security} really stops the start, and never one with the emergency switch. */
@DisplayName("SecurityConfig: starting with the client lists of /internal")
class SecurityConfigStartupTest {

    private static final String FORMER = "app.security.internal-clients=order-service";
    private static final String EMPTY = "app.security.internal-access=";
    private static final String[] BROKEN = {"app.security.internal-access[0].path=POST /internal/v1/store/cart-items",
            "app.security.internal-access[0].clients="};

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(WebMvcAutoConfiguration.class, SecurityAutoConfiguration.class))
            .withUserConfiguration(SecurityConfig.class)
            .withPropertyValues("oms.security.issuer-uri=http://idp.test/realms/oms",
                    "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs");

    @Test
    @DisplayName("ENFORCE: the committed lists start; the former setting, no list or an entry without a client do not")
    void enforce() {
        runner.run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues(FORMER).run(context -> assertThat(context).getFailure().rootCause()
                .hasMessageContaining("app.security.internal-clients is no longer read"));
        runner.withPropertyValues(EMPTY).run(context -> assertThat(context).getFailure().rootCause()
                .hasMessageContaining("at least one entry"));
        runner.withPropertyValues(BROKEN).run(context -> assertThat(context).getFailure().rootCause()
                .hasMessageContaining("must name at least one client"));
    }

    @Test
    @DisplayName("OPEN: starts with each of them")
    void open() {
        WebApplicationContextRunner open = runner.withPropertyValues("oms.security.internal-mode=OPEN");
        open.withPropertyValues(FORMER).run(context -> assertThat(context).hasNotFailed());
        open.withPropertyValues(EMPTY).run(context -> assertThat(context).hasNotFailed());
        open.withPropertyValues(BROKEN).run(context -> assertThat(context).hasNotFailed());
    }
}
