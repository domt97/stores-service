package com.dotran.oms.store.application.service.cartitems;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.command.cartitems.GetCartItemsCmd;
import com.dotran.oms.store.application.config.CartItemsLimits;
import com.dotran.oms.store.application.dto.cartitems.CartItemRow;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;
import com.dotran.oms.store.application.dto.cartitems.StoreKey;
import com.dotran.oms.store.application.dto.cartitems.StoreSku;
import com.dotran.oms.store.application.repository.MerchantRepository;
import com.dotran.oms.store.application.repository.StoreAvailabilityRepository;
import com.dotran.oms.store.application.repository.StoreProductRepository;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.application.service.orderquote.SkuCodes;
import com.dotran.oms.store.application.usecase.cartitems.GetCartItemsUseCase;
import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.enums.OpenReason;
import com.dotran.oms.store.domain.model.Store;
import com.dotran.oms.store.domain.model.StoreAvailability;
import com.dotran.oms.store.domain.valueobject.OpenStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Current facts of a cart's items and stores for cart-service (ADR 0011): the stores that are the named merchants' → the
 * merchants' statuses → the windows covering now → the SKUs, four queries whatever the size of the cart. Read-only and
 * advisory: statuses are raw, cart-service makes the flags, and order-service checks again at placement. The queries are
 * not one snapshot.
 *
 * <p>Not {@code @Transactional}: a permit ({@link CartItemsLimits}) is taken <b>before</b> the transaction, and so before
 * a database connection.
 */
@UseCase
@Slf4j
public class GetCartItemsService implements GetCartItemsUseCase {

    /** Bounds the queries once the read has its connection; the caller gives up after 1.5 s. */
    static final int TIMEOUT_SECONDS = 2;

    private final StoreRepository storeRepository;
    private final MerchantRepository merchantRepository;
    private final StoreAvailabilityRepository storeAvailabilityRepository;
    private final StoreProductRepository storeProductRepository;
    private final Clock clock;
    private final TransactionTemplate readOnly;
    private final Semaphore permits;
    private final long permitWaitMillis;

    public GetCartItemsService(StoreRepository storeRepository, MerchantRepository merchantRepository,
                               StoreAvailabilityRepository storeAvailabilityRepository,
                               StoreProductRepository storeProductRepository, Clock clock,
                               PlatformTransactionManager transactionManager, CartItemsLimits limits) {
        this.storeRepository = storeRepository;
        this.merchantRepository = merchantRepository;
        this.storeAvailabilityRepository = storeAvailabilityRepository;
        this.storeProductRepository = storeProductRepository;
        this.clock = clock;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.readOnly.setTimeout(TIMEOUT_SECONDS);
        // Fair: a waiting read is not overtaken until its wait is over.
        this.permits = new Semaphore(limits.getPermits(), true);
        this.permitWaitMillis = limits.getPermitWait().toMillis();
    }

    @Override
    public CartItemsDto get(GetCartItemsCmd cmd) {
        takePermit();
        try {
            return readOnly.execute(status -> read(cmd));
        } finally {
            permits.release();
        }
    }

    private void takePermit() {
        try {
            if (!permits.tryAcquire(permitWaitMillis, TimeUnit.MILLISECONDS)) {
                throw new CartItemsBusyException();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CartItemsBusyException();
        }
    }

    private CartItemsDto read(GetCartItemsCmd cmd) {
        Instant now = clock.instant();
        List<StoreKey> keys = cmd.stores().stream().map(s -> new StoreKey(s.merchantId(), s.storeId())).toList();
        // Everything below reads only for these stores: they are the named merchants' (system rule 4).
        Map<StoreKey, Store> stores = storeRepository.findAllByMerchantAndStore(keys).stream()
                .collect(Collectors.toMap(s -> new StoreKey(s.getMerchantId(), s.getId()), Function.identity()));
        if (stores.isEmpty()) {
            return new CartItemsDto(now, cmd.stores().stream().map(GetCartItemsService::notFound).toList());
        }
        Map<MerchantId, MerchantStatus> merchants = merchantRepository.findStatuses(
                stores.keySet().stream().map(StoreKey::merchantId).collect(Collectors.toSet()));
        Map<StoreId, List<StoreAvailability>> windows = storeAvailabilityRepository.findAllActiveCovering(
                        stores.keySet().stream().map(StoreKey::storeId).toList(), now).stream()
                .collect(Collectors.groupingBy(StoreAvailability::getStoreId));
        Map<UUID, Map<String, CartItemRow>> rows = storeProductRepository.findCartItemRows(lookup(cmd, stores)).stream()
                .collect(Collectors.groupingBy(CartItemRow::storeId,
                        Collectors.toMap(CartItemRow::sku, Function.identity(), (a, b) -> a)));

        return new CartItemsDto(now, cmd.stores().stream().map(requested -> {
            Store store = stores.get(new StoreKey(requested.merchantId(), requested.storeId()));
            return store == null ? notFound(requested)
                    : found(requested, store, merchants.get(store.getMerchantId()), now,
                            windows.getOrDefault(store.getId(), List.of()),
                            // not Map.of(): it throws on a null code
                            rows.getOrDefault(store.getId().getValue(), Collections.emptyMap()));
        }).toList());
    }

    private static List<StoreSku> lookup(GetCartItemsCmd cmd, Map<StoreKey, Store> stores) {
        return cmd.stores().stream()
                .filter(s -> stores.containsKey(new StoreKey(s.merchantId(), s.storeId())))
                .flatMap(s -> SkuCodes.existable(SkuCodes.distinct(s.skus())).stream()
                        .map(sku -> new StoreSku(s.storeId(), sku)))
                .toList();
    }

    private static CartItemsDto.StoreItems found(GetCartItemsCmd.StoreItems requested, Store store,
                                                 MerchantStatus merchantStatus, Instant now,
                                                 List<StoreAvailability> windows, Map<String, CartItemRow> rows) {
        OpenStatus openStatus = store.openAt(now, windows);
        if (openStatus.reasons().contains(OpenReason.INVALID_SCHEDULE)) {
            // Not WARN: every view of such a cart would repeat it. Counted by store.schedule.unreadable.
            log.debug("Store schedule cannot be read (time zone or business hours): storeId={}", store.getId().getValue());
        }
        List<CartItemsDto.Item> items = SkuCodes.distinct(requested.skus()).stream()
                .map(code -> rows.containsKey(code) ? CartItemsDto.Item.of(rows.get(code))
                        : CartItemsDto.Item.notFound(code))
                .toList();
        return new CartItemsDto.StoreItems(store.getMerchantId().getValue(), store.getId().getValue(), true,
                store.getName(), store.getStatus(), merchantStatus,
                store.getConfig() == null ? null : store.getConfig().getCurrency(), openStatus, items);
    }

    private static CartItemsDto.StoreItems notFound(GetCartItemsCmd.StoreItems requested) {
        return CartItemsDto.StoreItems.notFound(requested.merchantId().getValue(), requested.storeId().getValue(),
                SkuCodes.distinct(requested.skus()).stream().map(CartItemsDto.Item::notFound).toList());
    }
}
