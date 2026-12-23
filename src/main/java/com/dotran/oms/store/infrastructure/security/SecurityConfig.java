package com.dotran.oms.store.infrastructure.security;

import com.dotran.oms.core.security.OmsSecurity;
import com.dotran.oms.core.security.OmsSecurityProperties;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Access tokens (ADR 0008) with oms-core's {@link OmsSecurity}: three chains, settings under {@code oms.security}
 * (application.yaml). Every {@code /v1} request needs a user token, except the {@code anonymous-paths}: the three reads the
 * storefront makes (BR-USR-05). What the user may do is decided per merchant and store by {@code SellerAccessGuard} and
 * {@code MerchantAccessPolicy}. {@code /internal} is OPEN until the services authenticate to each other. The
 * {@code /v1/store/admin/**} paths need the {@code platform-admin} role from an {@code oms-admin} token. Every other path
 * is denied (API docs only with {@code public-docs}, localdev). No denial listener: stores has no actuator yet, the
 * WARN line per denial is the signal (D-A5).
 */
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
    public OmsSecurity omsSecurity(OmsSecurityProperties props) {
        return OmsSecurity.builder(props).build();
    }

    @Bean
    @Order(1)
    public SecurityFilterChain internalChain(HttpSecurity http, OmsSecurity security) throws Exception {
        return security.internalChain(http);
    }

    @Bean
    @Order(2)
    public SecurityFilterChain v1Chain(HttpSecurity http, OmsSecurity security) throws Exception {
        return security.v1Chain(http);
    }

    @Bean
    @Order(3)
    public SecurityFilterChain otherChain(HttpSecurity http, OmsSecurity security) throws Exception {
        return security.otherChain(http, rules -> { });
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
