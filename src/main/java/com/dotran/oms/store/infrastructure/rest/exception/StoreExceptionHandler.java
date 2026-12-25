package com.dotran.oms.store.infrastructure.rest.exception;

import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.store.domain.exception.StoreCurrencyFixedException;
import com.dotran.oms.store.domain.exception.StoreCodeTakenException;
import com.dotran.oms.store.application.impex.product.ImportBusyException;
import com.dotran.oms.store.application.impex.product.StoreImportRunningException;
import com.dotran.oms.store.application.service.cartitems.CartItemsBusyException;
import com.dotran.oms.store.application.service.orderquote.OrderQuoteBusyException;
import com.dotran.oms.store.domain.exception.CollectionChangedConcurrentlyException;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.domain.exception.OwnerConflictException;
import com.dotran.oms.store.domain.exception.ProductVersionConflictException;
import com.dotran.oms.store.domain.exception.SkuCodeInUseException;
import com.dotran.oms.store.domain.exception.MerchantCodeAlreadyExistsException;
import com.dotran.oms.store.domain.exception.MerchantLimitReachedException;
import com.dotran.oms.store.domain.exception.StoreAlreadyClosedException;
import com.dotran.oms.store.domain.exception.StoreNotFoundException;
import com.dotran.oms.store.infrastructure.metrics.AccessRefusalMetrics;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.store.infrastructure.metrics.InternalReadMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/**
 * stores-service's error answers, ahead of oms-core's advice (HIGHEST_PRECEDENCE: with two advices of the same type,
 * which one runs first is otherwise undefined). Every refusal of an access check ends here, so it is counted here
 * ({@link AccessRefusalMetrics}); without a {@link MeterRegistry} ({@code @WebMvcTest} slices) into a throwaway one.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class StoreExceptionHandler extends GlobalExceptionHandler {

    private final AccessRefusalMetrics refusals;
    private final InternalReadMetrics internalReads;

    public StoreExceptionHandler(ObjectProvider<MeterRegistry> registries) {
        this.refusals = new AccessRefusalMetrics(registries.getIfAvailable(SimpleMeterRegistry::new));
        this.internalReads = new InternalReadMetrics(registries);
    }

    @ExceptionHandler(value = {StoreNotFoundException.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse storeNotFoundException(Exception ex, HttpServletRequest request) {
        this.logError(ex);

        return ErrorResponse.builder()
                .error(ex.getMessage())
                .timestamp(Instant.now())
                .status(HttpStatus.NOT_FOUND.value())
                .path(request.getRequestURI())
                .build();
    }

    @ExceptionHandler(value = {StoreAlreadyClosedException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse storeAlreadyClosedException(StoreAlreadyClosedException ex, HttpServletRequest request) {
        this.logError(ex);

        return ErrorResponse.builder()
                .error(ex.getMessage())
                .timestamp(Instant.now())
                .status(HttpStatus.CONFLICT.value())
                .path(request.getRequestURI())
                .build();
    }

    @ExceptionHandler(value = {MerchantCodeAlreadyExistsException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse merchantCodeAlreadyExistsException(MerchantCodeAlreadyExistsException ex, HttpServletRequest request) {
        this.logError(ex);

        return ErrorResponse.builder()
                .error(ex.getMessage())
                .code(MerchantCodeAlreadyExistsException.CODE)
                .timestamp(Instant.now())
                .status(HttpStatus.CONFLICT.value())
                .path(request.getRequestURI())
                .build();
    }

    /** The account's sixth merchant (BR-MER-11): 409 {@code MERCHANT_LIMIT_REACHED}; counted, INFO, no stack trace. */
    @ExceptionHandler(value = {MerchantLimitReachedException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse merchantLimitReached(MerchantLimitReachedException ex, HttpServletRequest request) {
        refusals.merchantLimit();
        log.info("Merchant registration refused: {}", ex.getCode());
        return errorResponse(HttpStatus.CONFLICT, ex, request);
    }

    /** 409 {@code STORE_CODE_TAKEN} (create) or {@code STORE_CURRENCY_FIXED} (settings); nothing written, INFO. */
    @ExceptionHandler(value = {StoreCodeTakenException.class, StoreCurrencyFixedException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse storeConflict(BusinessException ex, HttpServletRequest request) {
        log.info("Store write refused: {}", ex.getCode());
        return errorResponse(HttpStatus.CONFLICT, ex, request);
    }

    @ExceptionHandler(value = {ProductVersionConflictException.class, SkuCodeInUseException.class,
            CollectionChangedConcurrentlyException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse productConflict(RuntimeException ex, HttpServletRequest request) {
        this.logError(ex);

        return ErrorResponse.builder()
                .error(ex.getMessage())
                .timestamp(Instant.now())
                .status(HttpStatus.CONFLICT.value())
                .path(request.getRequestURI())
                .build();
    }

    /** Server saturated with imports for the whole wait (BR-CAT-13): 503 with Retry-After. Logged at WARN by the service. */
    @ExceptionHandler(value = {ImportBusyException.class})
    public ResponseEntity<ErrorResponse> importBusy(ImportBusyException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(ErrorResponse.builder()
                        .error(ex.getMessage())
                        .timestamp(Instant.now())
                        .status(HttpStatus.SERVICE_UNAVAILABLE.value())
                        .path(request.getRequestURI())
                        .build());
    }

    /** Too many cart reads at once (ADR 0011): 503 {@code CART_ITEMS_BUSY} with {@code Retry-After}; counted, INFO. */
    @ExceptionHandler(value = {CartItemsBusyException.class})
    public ResponseEntity<ErrorResponse> cartItemsBusy(CartItemsBusyException ex, HttpServletRequest request) {
        internalReads.cartItemsRefused();
        log.info("Cart read refused: no permit");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(CartItemsBusyException.RETRY_AFTER_SECONDS))
                .body(ErrorResponse.builder()
                        .error(ex.getMessage())
                        .code(CartItemsBusyException.CODE)
                        .timestamp(Instant.now())
                        .status(HttpStatus.SERVICE_UNAVAILABLE.value())
                        .path(request.getRequestURI())
                        .build());
    }

    /** Too many order quotes at once (ADR 0011): 503 {@code ORDER_QUOTE_BUSY} with {@code Retry-After}; counted, INFO. */
    @ExceptionHandler(value = {OrderQuoteBusyException.class})
    public ResponseEntity<ErrorResponse> orderQuoteBusy(OrderQuoteBusyException ex, HttpServletRequest request) {
        internalReads.orderQuoteRefused();
        log.info("Order quote refused: no permit");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(OrderQuoteBusyException.RETRY_AFTER_SECONDS))
                .body(ErrorResponse.builder()
                        .error(ex.getMessage())
                        .code(OrderQuoteBusyException.CODE)
                        .timestamp(Instant.now())
                        .status(HttpStatus.SERVICE_UNAVAILABLE.value())
                        .path(request.getRequestURI())
                        .build());
    }

    /**
     * A member write whose lock wait ran out (or a seller write's, on the acting member's row): 503
     * {@code MEMBER_BUSY} with {@code Retry-After}, WARN without a stack trace.
     */
    @ExceptionHandler(value = {MemberBusyException.class})
    public ResponseEntity<ErrorResponse> memberBusy(MemberBusyException ex, HttpServletRequest request) {
        refusals.busy();
        log.warn("Member write busy: {}", ex.getCause() == null ? "-" : ex.getCause().getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(MemberBusyException.RETRY_AFTER_SECONDS))
                .body(ErrorResponse.builder()
                        .error(ex.getMessage())
                        .code(MemberBusyException.CODE)
                        .timestamp(Instant.now())
                        .status(HttpStatus.SERVICE_UNAVAILABLE.value())
                        .path(request.getRequestURI())
                        .build());
    }

    /**
     * A 404 of the access checks, on the member and the seller endpoints (non-member, store not held, wrong invitation
     * id): the usual body, logged at INFO without a stack trace so a flood of wrong ids does not fill the error log.
     */
    @ExceptionHandler(value = {MemberAccessNotFoundException.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse memberAccessNotFound(MemberAccessNotFoundException ex, HttpServletRequest request) {
        refusals.notFound();
        log.info("Member access 404: {}", ex.getMessage());
        return errorResponse(HttpStatus.NOT_FOUND, ex, request);
    }

    /** The role does not allow the action: oms-core's 403, counted. */
    @Override
    @ExceptionHandler(value = {ForbiddenException.class})
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ErrorResponse forbiddenException(ForbiddenException ex, HttpServletRequest request) {
        refusals.forbidden();
        return super.forbiddenException(ex, request);
    }

    /** A 409 of the invitation flow with its code (INVITATION_USED, …); INFO, no stack trace. */
    @ExceptionHandler(value = {MemberConflictException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse memberConflict(MemberConflictException ex, HttpServletRequest request) {
        log.info("Member conflict: {}", ex.getCode());
        return errorResponse(HttpStatus.CONFLICT, ex, request);
    }

    /** An OWNER assignment lost to a concurrent membership write: 409 {@code OWNER_CONFLICT}, nothing written. */
    @ExceptionHandler(value = {OwnerConflictException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse ownerConflict(OwnerConflictException ex, HttpServletRequest request) {
        log.info("Owner assignment conflict");
        return ErrorResponse.builder()
                .error(ex.getMessage())
                .code(OwnerConflictException.CODE)
                .timestamp(Instant.now())
                .status(HttpStatus.CONFLICT.value())
                .path(request.getRequestURI())
                .build();
    }

    /** This store already has an import running (BR-CAT-13): 409. Logged at WARN by the service. */
    @ExceptionHandler(value = {StoreImportRunningException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse storeImportRunning(StoreImportRunningException ex, HttpServletRequest request) {
        return ErrorResponse.builder()
                .error(ex.getMessage())
                .timestamp(Instant.now())
                .status(HttpStatus.CONFLICT.value())
                .path(request.getRequestURI())
                .build();
    }
}
