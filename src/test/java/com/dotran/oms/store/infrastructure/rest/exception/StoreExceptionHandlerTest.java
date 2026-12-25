package com.dotran.oms.store.infrastructure.rest.exception;

import com.dotran.oms.store.domain.exception.StoreCurrencyFixedException;
import com.dotran.oms.store.domain.exception.StoreCodeTakenException;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.exception.CollectionChangedConcurrentlyException;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.MerchantCodeAlreadyExistsException;
import com.dotran.oms.store.domain.exception.MerchantLimitReachedException;
import com.dotran.oms.store.application.impex.product.ImportBusyException;
import com.dotran.oms.store.application.impex.product.StoreImportRunningException;
import com.dotran.oms.store.application.service.cartitems.CartItemsBusyException;
import com.dotran.oms.store.application.service.orderquote.OrderQuoteBusyException;
import com.dotran.oms.store.domain.exception.StoreAlreadyClosedException;
import com.dotran.oms.store.domain.exception.ProductVersionConflictException;
import com.dotran.oms.store.domain.exception.SkuCodeInUseException;
import com.dotran.oms.store.domain.exception.StoreNotFoundException;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StoreExceptionHandler")
class StoreExceptionHandlerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final StoreExceptionHandler handler = handler(registry);

    /** The provider as Spring gives it, with or without a registry bean. */
    private static StoreExceptionHandler handler(MeterRegistry registry) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        if (registry != null) {
            beans.registerSingleton("meterRegistry", registry);
        }
        return new StoreExceptionHandler(beans.getBeanProvider(MeterRegistry.class));
    }

    /** {@code NOT_FOUND, FORBIDDEN, busy} as counted so far. */
    private List<Double> refusals() {
        return List.of(registry.get("store.access.denied").tag("reason", "NOT_FOUND").counter().count(),
                registry.get("store.access.denied").tag("reason", "FORBIDDEN").counter().count(),
                registry.get("store.member.busy").counter().count());
    }

    @Mock
    private HttpServletRequest request;

    @Test
    @DisplayName("each refusal of an access check counts once, under its own reason, and keeps its answer")
    void refusalsAreCounted() {
        assertThat(refusals()).as("read 0 before the first refusal").containsExactly(0.0, 0.0, 0.0);

        assertThat(handler.memberAccessNotFound(new MemberAccessNotFoundException("Store not found"), request).getStatus())
                .isEqualTo(404);
        assertThat(refusals()).containsExactly(1.0, 0.0, 0.0);
        ErrorResponse forbidden = handler.forbiddenException(new ForbiddenException(), request);
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(forbidden.getCode()).isEqualTo("FORBIDDEN");
        assertThat(refusals()).containsExactly(1.0, 1.0, 0.0);
        assertThat(handler.memberBusy(new MemberBusyException(new RuntimeException("x")), request).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(refusals()).containsExactly(1.0, 1.0, 1.0);

        for (Meter meter : registry.getMeters()) {
            assertThat(meter.getId().getTags()).extracting(Tag::getKey).isSubsetOf("reason");
        }
    }

    @Test
    @DisplayName("a taken store code and a changed store currency: 409, each with its own code")
    void storeConflicts() {
        ErrorResponse taken = handler.storeConflict(new StoreCodeTakenException(), request);
        assertThat(List.of(taken.getStatus(), taken.getCode())).containsExactly(409, "STORE_CODE_TAKEN");
        ErrorResponse fixed = handler.storeConflict(new StoreCurrencyFixedException("VND"), request);
        assertThat(List.of(fixed.getStatus(), fixed.getCode())).containsExactly(409, "STORE_CURRENCY_FIXED");
        assertThat(fixed.getError()).contains("VND");
    }

    @Test
    @DisplayName("the two 409s of a registration have their own code; only the limit is counted")
    void registrationConflicts() {
        ErrorResponse taken = handler.merchantCodeAlreadyExistsException(new MerchantCodeAlreadyExistsException(), request);
        assertThat(taken.getStatus()).isEqualTo(409);
        assertThat(taken.getCode()).isEqualTo("MERCHANT_CODE_TAKEN");
        assertThat(registry.get("store.merchant.limit_reached").counter().count()).isZero();

        ErrorResponse limit = handler.merchantLimitReached(new MerchantLimitReachedException(), request);
        assertThat(limit.getStatus()).isEqualTo(409);
        assertThat(limit.getCode()).isEqualTo("MERCHANT_LIMIT_REACHED");
        assertThat(limit.getError()).isEqualTo("You can register at most 5 merchants");
        assertThat(registry.get("store.merchant.limit_reached").counter().count()).isEqualTo(1);
        assertThat(refusals()).containsExactly(0.0, 0.0, 0.0);
    }

    @Test
    @DisplayName("an ordinary 404 is not a refusal")
    void ordinaryNotFoundIsNotCounted() {
        handler.storeNotFoundException(new StoreNotFoundException(), request);
        handler.notFoundException(new NotFoundException("Merchant not found"), request);

        assertThat(refusals()).containsExactly(0.0, 0.0, 0.0);
    }

    @Test
    @DisplayName("without a registry (web slices) the answers are the same")
    void worksWithoutRegistry() {
        assertThat(handler(null).forbiddenException(new ForbiddenException(), request).getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("runs before oms-core's advice, whose 403 is not counted")
    void runsFirst() {
        assertThat(StoreExceptionHandler.class.getAnnotation(Order.class).value()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }

    @Test
    @DisplayName("storeNotFoundException returns 404 with error details")
    void storeNotFoundException_returns404() {
        StoreNotFoundException ex = new StoreNotFoundException();
        when(request.getRequestURI()).thenReturn("/api/stores/123");

        ErrorResponse response = handler.storeNotFoundException(ex, request);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(response.getPath()).isEqualTo("/api/stores/123");
        assertThat(response.getTimestamp()).isNotNull();
    }

    @Test
    @DisplayName("storeAlreadyClosedException returns 409 with error details")
    void storeAlreadyClosedException_returns409() {
        StoreAlreadyClosedException ex = new StoreAlreadyClosedException();
        when(request.getRequestURI()).thenReturn("/api/stores/123/close");

        ErrorResponse response = handler.storeAlreadyClosedException(ex, request);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(response.getPath()).isEqualTo("/api/stores/123/close");
        assertThat(response.getTimestamp()).isNotNull();
    }

    @Test
    @DisplayName("productConflict returns 409 with the message for a version conflict and a SKU code in use")
    void productConflict_returns409() {
        when(request.getRequestURI()).thenReturn("/v1/store/merchants/m/stores/s/products/p");

        ErrorResponse version = handler.productConflict(new ProductVersionConflictException("changed"), request);
        ErrorResponse code = handler.productConflict(new SkuCodeInUseException("in use"), request);

        assertThat(version.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(version.getError()).isEqualTo("changed");
        assertThat(code.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(code.getError()).isEqualTo("in use");
    }

    @Test
    @DisplayName("importBusy returns 503 with Retry-After and the message")
    void importBusy_returns503_withRetryAfter() {
        when(request.getRequestURI()).thenReturn("/v1/store/merchants/m/stores/s/products/import");

        ResponseEntity<ErrorResponse> response = handler.importBusy(new ImportBusyException(10), request);

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("10");
        assertThat(response.getBody().getError()).isEqualTo("The server is busy with other imports; try again in 10 seconds");
        assertThat(response.getBody().getStatus()).isEqualTo(503);
    }

    @Test
    @DisplayName("a refused order quote and a refused cart read are 503 and count once, each on its own counter")
    void internalReadsRefused() {
        assertThat(handler.orderQuoteBusy(new OrderQuoteBusyException(), request).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(internalReads()).containsExactly(1.0, 0.0);

        assertThat(handler.cartItemsBusy(new CartItemsBusyException(), request).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(internalReads()).containsExactly(1.0, 1.0);
    }

    /** {@code order quotes, cart reads} refused so far. */
    private List<Double> internalReads() {
        return List.of(registry.get("store.order_quote.refused").counter().count(),
                registry.get("store.cart_items.refused").counter().count());
    }

    @Test
    @DisplayName("storeImportRunning returns 409 with the message")
    void storeImportRunning_returns409() {
        when(request.getRequestURI()).thenReturn("/v1/store/merchants/m/stores/s/products/import");

        ErrorResponse response = handler.storeImportRunning(new StoreImportRunningException(), request);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getError()).isEqualTo("An import for this store is already running; wait for it to finish");
    }

    @Test
    @DisplayName("productConflict returns 409 for a collection changed by a concurrent request")
    void collectionChangedConcurrently_returns409() {
        when(request.getRequestURI()).thenReturn("/v1/store/merchants/m/stores/s/collections/c/add-products");

        ErrorResponse response = handler.productConflict(new CollectionChangedConcurrentlyException(), request);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getError()).isEqualTo(Constants.ERROR_MSG_COLLECTION_CONCURRENT_CHANGE);
    }
}
