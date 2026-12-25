package com.dotran.oms.store.infrastructure.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code app.security}: which services may call which {@code /internal} path (ADR 0011). A path in no entry is refused for
 * everybody. {@link #rules()} checks the settings; it is called only while {@code /internal} is enforced, so a mistake
 * here never stops a start with the emergency switch ({@code oms.security.internal-mode=OPEN}). For that reason these are
 * no {@code @Validated} constraints.
 */
@Getter
@Setter
public class InternalAccess {

    private static final String PROPERTY = "app.security.internal-access";
    /** By name: {@code HttpMethod.valueOf} accepts any text, so a typo would silently refuse everybody. */
    private static final Map<String, HttpMethod> METHODS = Map.of("GET", HttpMethod.GET, "POST", HttpMethod.POST,
            "PUT", HttpMethod.PUT, "PATCH", HttpMethod.PATCH, "DELETE", HttpMethod.DELETE);

    private List<Entry> internalAccess = List.of();

    /** The former setting, one list for every path. Read only to refuse it: it would be ignored silently. */
    private List<String> internalClients = List.of();

    @Getter
    @Setter
    public static class Entry {
        /** Method and path, e.g. {@code POST /internal/v1/store/cart-items}; {@code *} stands for one path segment. */
        private String path;
        private List<String> clients = List.of();
    }

    /** One checked entry. */
    record Rule(AntPathRequestMatcher matcher, InternalClientRule clients) {
    }

    /** The checked entries in their order; an {@link IllegalStateException} names what is wrong. */
    List<Rule> rules() {
        if (internalClients != null && internalClients.stream().anyMatch(c -> c != null && !c.isBlank())) {
            throw new IllegalStateException("app.security.internal-clients is no longer read: name the clients per path in "
                    + PROPERTY);
        }
        if (internalAccess == null || internalAccess.isEmpty()) {
            throw new IllegalStateException(PROPERTY + " must have at least one entry");
        }
        List<Rule> rules = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Entry entry : internalAccess) {
            String path = entry == null || entry.getPath() == null ? "" : entry.getPath();
            String[] parts = path.split(" ", -1);
            HttpMethod method = METHODS.get(parts[0]);
            if (parts.length != 2 || method == null || !parts[1].startsWith("/internal/") || parts[1].contains("**")) {
                throw new IllegalStateException(PROPERTY + ": '" + path
                        + "' must be '<GET|POST|PUT|PATCH|DELETE> /internal/...' without **");
            }
            if (!seen.add(path)) {
                throw new IllegalStateException(PROPERTY + ": '" + path + "' is there twice");
            }
            rules.add(new Rule(AntPathRequestMatcher.antMatcher(method, parts[1]),
                    new InternalClientRule(path, entry.getClients())));
        }
        return rules;
    }
}
