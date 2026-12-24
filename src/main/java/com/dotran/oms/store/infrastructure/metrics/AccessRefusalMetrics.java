package com.dotran.oms.store.infrastructure.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Counts the requests the access checks of the use cases refuse, after the security chains let them pass (those are
 * {@code store.security.denied}), and the registrations the merchant limit refuses. Tags never carry an id. All counters
 * read 0 before the first refusal.
 * <ul>
 *   <li>{@code store.access.denied{reason=NOT_FOUND}}: not a member, a store not held, a wrong member or invitation id.
 *       An OWNER naming another merchant's store on a store, catalog, collection or import endpoint is <b>not</b> counted
 *       (the use case answers an ordinary 404); on invite and member edit it is.</li>
 *   <li>{@code store.access.denied{reason=FORBIDDEN}}: the role, or the action itself (e.g. editing oneself), is not
 *       allowed.</li>
 *   <li>{@code store.member.busy}: 503 {@code MEMBER_BUSY}: a lock wait, deadlock or deadline of a member write, or a
 *       seller write's wait for the acting member's row. The admin republish answers a busy member with 200 and is not
 *       counted.</li>
 *   <li>{@code store.merchant.limit_reached}: 409 {@code MERCHANT_LIMIT_REACHED}, a registration beyond the account's limit
 *       (BR-MER-11).</li>
 * </ul>
 */
public class AccessRefusalMetrics {

    static final String DENIED = "store.access.denied";
    static final String BUSY = "store.member.busy";
    static final String MERCHANT_LIMIT = "store.merchant.limit_reached";

    private final Counter notFound;
    private final Counter forbidden;
    private final Counter busy;
    private final Counter merchantLimit;

    public AccessRefusalMetrics(MeterRegistry registry) {
        this.notFound = denied(registry, "NOT_FOUND");
        this.forbidden = denied(registry, "FORBIDDEN");
        this.busy = Counter.builder(BUSY).description("Writes refused with 503 MEMBER_BUSY: lock wait, deadlock or deadline")
                .register(registry);
        this.merchantLimit = Counter.builder(MERCHANT_LIMIT)
                .description("Merchant registrations refused: the account has registered as many as it may").register(registry);
    }

    private static Counter denied(MeterRegistry registry, String reason) {
        return Counter.builder(DENIED).tag("reason", reason)
                .description("Calls refused: the caller's membership does not allow them").register(registry);
    }

    public void notFound() {
        notFound.increment();
    }

    public void forbidden() {
        forbidden.increment();
    }

    public void busy() {
        busy.increment();
    }

    public void merchantLimit() {
        merchantLimit.increment();
    }
}
