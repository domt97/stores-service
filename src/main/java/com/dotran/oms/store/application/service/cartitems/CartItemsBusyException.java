package com.dotran.oms.store.application.service.cartitems;

/** No permit for another cart read within the wait (ADR 0011): 503 {@code CART_ITEMS_BUSY}, no connection was asked for. */
public class CartItemsBusyException extends RuntimeException {

    public static final String CODE = "CART_ITEMS_BUSY";
    public static final int RETRY_AFTER_SECONDS = 1;

    public CartItemsBusyException() {
        super("Too many cart reads at the moment, try again");
    }
}
