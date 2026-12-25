package com.dotran.oms.store.application.service.orderquote;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.store.application.command.orderquote.GetOrderQuoteCmd;
import com.dotran.oms.store.application.config.OrderQuoteLimits;
import com.dotran.oms.store.application.dto.orderquote.OrderQuoteDto;
import com.dotran.oms.store.application.dto.orderquote.SkuQuoteRow;
import com.dotran.oms.store.application.repository.MerchantRepository;
import com.dotran.oms.store.application.repository.StoreAvailabilityRepository;
import com.dotran.oms.store.application.repository.StoreProductRepository;
import com.dotran.oms.store.application.repository.StoreRepository;
import com.dotran.oms.store.application.usecase.orderquote.GetOrderQuoteUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.enums.OpenReason;
import com.dotran.oms.store.domain.model.Merchant;
import com.dotran.oms.store.domain.model.Store;
import com.dotran.oms.store.domain.model.StoreAvailability;
import com.dotran.oms.store.domain.valueobject.OpenStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Internal order quote for order-service (ADR 0007): merchant (404) → the merchant's store (404) → the windows covering
 * now → the requested SKUs → open status. Read-only and advisory: statuses and currencies are returned raw, and
 * order-service applies the placement rules. Nothing is written.
 *
 * <p>Not {@code @Transactional}: a permit ({@link OrderQuoteLimits}) is taken <b>before</b> the transaction
 * ({@link LimitedReads}).
 */
@UseCase
@Slf4j
public class GetOrderQuoteService implements GetOrderQuoteUseCase {

    private final MerchantRepository merchantRepository;
    private final StoreRepository storeRepository;
    private final StoreAvailabilityRepository storeAvailabilityRepository;
    private final StoreProductRepository storeProductRepository;
    private final Clock clock;
    private final LimitedReads reads;

    public GetOrderQuoteService(MerchantRepository merchantRepository, StoreRepository storeRepository,
                                StoreAvailabilityRepository storeAvailabilityRepository,
                                StoreProductRepository storeProductRepository, Clock clock,
                                PlatformTransactionManager transactionManager, OrderQuoteLimits limits) {
        this.merchantRepository = merchantRepository;
        this.storeRepository = storeRepository;
        this.storeAvailabilityRepository = storeAvailabilityRepository;
        this.storeProductRepository = storeProductRepository;
        this.clock = clock;
        this.reads = new LimitedReads(transactionManager, limits.getPermits(), limits.getPermitWait(), OrderQuoteBusyException::new);
    }

    @Override
    public OrderQuoteDto get(GetOrderQuoteCmd cmd) {
        return reads.run(() -> read(cmd));
    }

    private OrderQuoteDto read(GetOrderQuoteCmd cmd) {
        Merchant merchant = merchantRepository.findById(cmd.merchantId())
                .orElseThrow(() -> new NotFoundException(Constants.ERROR_MSG_MERCHANT_NOT_FOUND));
        Store store = storeRepository.findByMerchantIdAndStoreId(cmd.merchantId(), cmd.storeId())
                .orElseThrow(() -> new NotFoundException(Constants.ERROR_MSG_STORE_NOT_FOUND));
        Instant now = clock.instant();

        List<StoreAvailability> windows = storeAvailabilityRepository.findActiveCovering(store.getId(), now);
        OpenStatus openStatus = store.openAt(now, windows);
        if (openStatus.reasons().contains(OpenReason.INVALID_SCHEDULE)) {
            log.warn("Store schedule cannot be read (time zone or business hours): storeId={}", store.getId().getValue());
        }

        Set<String> requested = SkuCodes.distinct(cmd.skus());
        List<SKU> lookup = SkuCodes.existable(requested);
        Map<String, SkuQuoteRow> rows = lookup.isEmpty() ? Collections.emptyMap() // not Map.of(): it throws on a null code
                : storeProductRepository.findSkuQuoteRows(store.getId(), lookup).stream()
                        .collect(Collectors.toMap(SkuQuoteRow::sku, Function.identity(), (a, b) -> a));
        List<OrderQuoteDto.SkuQuote> skus = requested.stream()
                .map(code -> rows.containsKey(code) ? OrderQuoteDto.SkuQuote.of(rows.get(code))
                        : OrderQuoteDto.SkuQuote.notFound(code))
                .toList();

        var config = store.getConfig();
        return OrderQuoteDto.builder()
                .storeId(store.getId().getValue())
                .code(store.getCode())
                .name(store.getName())
                .status(store.getStatus())
                .address(store.getAddress())
                .timeZone(config == null ? null : config.getTimeZone())
                .currency(config == null ? null : config.getCurrency())
                .autoAcceptOrder(config != null && config.isAutoAcceptOrder())
                .allowPreOrder(config != null && config.isAllowPreOrder())
                .maxOrdersPerDay(config == null ? null : config.getMaxOrdersPerDay())
                .preparationTimeMinutes(config == null ? null : config.getPreparationTimeMinutes())
                .merchantStatus(merchant.getStatus())
                .now(now)
                .localDate(store.localDate(now).orElse(null))
                .openStatus(openStatus)
                .skus(skus)
                .build();
    }
}
