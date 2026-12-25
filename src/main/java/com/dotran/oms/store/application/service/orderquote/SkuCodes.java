package com.dotran.oms.store.application.service.orderquote;

import com.dotran.oms.core.domain.id.SKU;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** How the internal reads (order quote, cart items) treat the SKU codes another service sends. */
public final class SkuCodes {

    /** {@code product_skus.sku} is VARCHAR(100): a longer code cannot exist. */
    static final int MAX_LENGTH = 100;

    private SkuCodes() {
    }

    /** The distinct codes in request order, null included; no list counts as an empty one. */
    public static Set<String> distinct(Collection<String> codes) {
        return new LinkedHashSet<>(codes == null ? List.of() : codes);
    }

    /**
     * The codes worth a query, matched exactly. A null, blank, too long or NUL-containing code cannot exist (Postgres text
     * refuses NUL; other control characters can be stored by the SKU write paths): it is answered as not found.
     */
    public static List<SKU> existable(Set<String> codes) {
        return codes.stream().filter(SkuCodes::canExist).map(SKU::of).toList();
    }

    private static boolean canExist(String code) {
        return code != null && !code.isBlank() && code.length() <= MAX_LENGTH && code.indexOf('\u0000') < 0;
    }
}
