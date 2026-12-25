package com.dotran.oms.store.infrastructure.metrics;

import com.dotran.oms.store.domain.enums.OpenReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Collection;

/**
 * Counts what the internal reads (order quote, cart items) meet. No tag, never an id; the counters read 0 before the first
 * case, and registering them twice gives the same counter. Without a {@link MeterRegistry} ({@code @WebMvcTest} slices)
 * into a throwaway one.
 * <ul>
 *   <li>{@code store.cart_items.refused}: 503 {@code CART_ITEMS_BUSY}, no permit for another cart read.</li>
 *   <li>{@code store.order_quote.refused}: 503 {@code ORDER_QUOTE_BUSY}, no permit for another order quote.</li>
 *   <li>{@code store.schedule.unreadable}: a store answered with {@code INVALID_SCHEDULE} (its time zone or business day
 *       cannot be read, so it counts as closed), once per store and answer.</li>
 * </ul>
 */
public class InternalReadMetrics {

    static final String CART_ITEMS_REFUSED = "store.cart_items.refused";
    static final String ORDER_QUOTE_REFUSED = "store.order_quote.refused";
    static final String SCHEDULE_UNREADABLE = "store.schedule.unreadable";

    private final Counter cartItemsRefused;
    private final Counter orderQuoteRefused;
    private final Counter scheduleUnreadable;

    public InternalReadMetrics(ObjectProvider<MeterRegistry> registries) {
        MeterRegistry registry = registries.getIfAvailable(SimpleMeterRegistry::new);
        this.cartItemsRefused = Counter.builder(CART_ITEMS_REFUSED)
                .description("Cart reads refused with 503 CART_ITEMS_BUSY: too many at once").register(registry);
        this.orderQuoteRefused = Counter.builder(ORDER_QUOTE_REFUSED)
                .description("Order quotes refused with 503 ORDER_QUOTE_BUSY: too many at once").register(registry);
        this.scheduleUnreadable = Counter.builder(SCHEDULE_UNREADABLE)
                .description("Stores answered as closed because their schedule cannot be read").register(registry);
    }

    public void cartItemsRefused() {
        cartItemsRefused.increment();
    }

    public void orderQuoteRefused() {
        orderQuoteRefused.increment();
    }

    /** One store's answer. */
    public void answered(Collection<OpenReason> reasons) {
        if (reasons.contains(OpenReason.INVALID_SCHEDULE)) {
            scheduleUnreadable.increment();
        }
    }
}
