package com.dotran.oms.store.infrastructure.security;

import com.dotran.oms.core.security.OmsSecurity;
import com.dotran.oms.core.security.OmsSecurityProperties;
import com.dotran.oms.core.security.SecurityDenialListener;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Access tokens (ADR 0008) with oms-core's {@link OmsSecurity}: three chains, settings under {@code oms.security}
 * (application.yaml). Every {@code /v1} request needs a user token, except the {@code anonymous-paths}: the three reads the
 * storefront makes (BR-USR-05). What the user may do is decided per merchant and store by {@code SellerAccessGuard} and
 * {@code MerchantAccessPolicy}. {@code /internal} needs a service token of a client this service names
 * for that path ({@link InternalAccess}); a path without an entry is refused. The {@code /v1/store/admin/**} paths need the {@code platform-admin} role from an {@code oms-admin} token. Every other path
 * is denied, except the actuator health and metrics on the management port ({@link ManagementPortRequestMatcher}; Spring
 * Boot applies this filter chain to the management context too) and the API docs with {@code public-docs} (localdev).
 * Denials are counted ({@code store.security.denied{reason}}), and so are failed key fetches
 * ({@code security.jwks.fetch.failures}), when a {@link MeterRegistry} exists (not in the {@code @WebMvcTest} slices).
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = SecurityConfig.BEARER, type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class SecurityConfig {

    /** The OpenAPI security scheme name used by {@code @SecurityRequirement} on the controllers. */
    public static final String BEARER = "bearer";

    @Bean
    @ConfigurationProperties("oms.security")
    public OmsSecurityProperties omsSecurityProperties() {
        return new OmsSecurityProperties();
    }

    @Bean
    @ConfigurationProperties("app.security")
    public InternalAccess internalAccess() {
        return new InternalAccess();
    }

    @Bean
    public OmsSecurity omsSecurity(OmsSecurityProperties props, ObjectProvider<MeterRegistry> registries) {
        MeterRegistry registry = registries.getIfAvailable();
        SecurityDenialListener listener = registry == null ? SecurityDenialListener.NONE
                : new MicrometerSecurityDenialListener(registry);
        OmsSecurity security = OmsSecurity.builder(props).denialListener(listener).build();
        if (registry != null) {
            Gauge.builder("security.jwks.fetch.failures", security, OmsSecurity::keyFetchFailures)
                    .description("Failed fetches of the identity provider's signing keys in a row").register(registry);
        }
        return security;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain internalChain(HttpSecurity http, OmsSecurity security, OmsSecurityProperties props,
                                             InternalAccess access) throws Exception {
        // OPEN (the emergency switch) lets calls without a token through, which these rules would refuse.
        if (props.getInternalMode() != OmsSecurityProperties.InternalMode.OPEN) {
            List<InternalAccess.Rule> entries = access.rules();
            http.authorizeHttpRequests(rules -> {
                entries.forEach(e -> rules.requestMatchers(e.matcher()).access(e.clients()));
                // oms-core's own last rule lets any valid service token through: a path without an entry ends here.
                rules.requestMatchers(AnyRequestMatcher.INSTANCE).denyAll();
            });
        } else {
            warnOfBrokenAccess(access);
        }
        return security.internalChain(http);
    }

    /** OPEN never refuses to start, but says what will stop the start once {@code /internal} is enforced again. */
    private static void warnOfBrokenAccess(InternalAccess access) {
        try {
            access.rules();
        } catch (RuntimeException e) {
            log.warn("oms.security.internal-mode=OPEN: a start with ENFORCE would fail: {}", e.getMessage());
        }
    }

    @Bean
    @Order(2)
    public SecurityFilterChain v1Chain(HttpSecurity http, OmsSecurity security) throws Exception {
        return security.v1Chain(http);
    }

    @Bean
    @Order(3)
    public SecurityFilterChain otherChain(HttpSecurity http, OmsSecurity security, Environment environment)
            throws Exception {
        AndRequestMatcher actuator = new AndRequestMatcher(new ManagementPortRequestMatcher(environment),
                new OrRequestMatcher(AntPathRequestMatcher.antMatcher("/actuator/health/**"),
                        AntPathRequestMatcher.antMatcher("/actuator/metrics/**")));
        return security.otherChain(http, rules -> rules.requestMatchers(actuator).permitAll());
    }

    /** Resolves {@code @CurrentUser UserId} parameters. Static: no cycle with the security beans. */
    @Configuration(proxyBeanMethods = false)
    static class CurrentUserMvcConfig implements WebMvcConfigurer {

        private final OmsSecurity security;

        CurrentUserMvcConfig(OmsSecurity security) {
            this.security = security;
        }

        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(security.currentUserResolver());
        }
    }
}
