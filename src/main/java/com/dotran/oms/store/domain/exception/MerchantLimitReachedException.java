package com.dotran.oms.store.domain.exception;

import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.store.domain.model.Merchant;

/** The account has registered as many merchants as it may (BR-MER-11): 409, nothing written. */
public class MerchantLimitReachedException extends BusinessException {

    public static final String CODE = "MERCHANT_LIMIT_REACHED";

    public MerchantLimitReachedException() {
        super("You can register at most " + Merchant.MAX_REGISTERED_PER_USER + " merchants", CODE);
    }
}
