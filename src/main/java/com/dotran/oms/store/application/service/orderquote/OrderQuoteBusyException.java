package com.dotran.oms.store.application.service.orderquote;

/** No permit for another order quote within the wait (ADR 0011): 503 {@code ORDER_QUOTE_BUSY}, no connection was asked for. */
public class OrderQuoteBusyException extends RuntimeException {

    public static final String CODE = "ORDER_QUOTE_BUSY";
    public static final int RETRY_AFTER_SECONDS = 1;

    public OrderQuoteBusyException() {
        super("Too many order quotes at the moment, try again");
    }
}
