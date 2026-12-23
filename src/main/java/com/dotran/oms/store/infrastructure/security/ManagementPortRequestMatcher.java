package com.dotran.oms.store.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * True only for a request that arrived on the management port (actuator, 9048). The port is the socket's
 * ({@link HttpServletRequest#getLocalPort()}), never {@code getServerPort()}, which comes from the {@code Host} or
 * {@code X-Forwarded-Port} header a client chooses. The management port is read from the Environment on each request
 * ({@code local.management.port}, set when the management server starts; under random ports it is unknown when the
 * chains are built). No match when it is unknown, or when it equals {@code local.server.port} (actuator on the main
 * port, e.g. {@code MANAGEMENT_SERVER_PORT=8048}, stays denied): actuator fails closed.
 */
public class ManagementPortRequestMatcher implements RequestMatcher {

    static final String MANAGEMENT_PORT = "local.management.port";
    static final String SERVER_PORT = "local.server.port";

    private final Environment environment;

    public ManagementPortRequestMatcher(Environment environment) {
        this.environment = environment;
    }

    @Override
    public boolean matches(HttpServletRequest request) {
        Integer management = environment.getProperty(MANAGEMENT_PORT, Integer.class);
        if (management == null || management <= 0) {
            return false;
        }
        Integer server = environment.getProperty(SERVER_PORT, Integer.class);
        if (management.equals(server)) {
            return false;
        }
        return request.getLocalPort() == management;
    }
}
