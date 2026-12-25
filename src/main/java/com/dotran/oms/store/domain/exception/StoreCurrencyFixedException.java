package com.dotran.oms.store.domain.exception;

import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.store.common.constants.Constants;

/** The settings name another currency than the store has: 409, nothing written (decided 2026-12-25). */
public class StoreCurrencyFixedException extends BusinessException {

    public static final String CODE = "STORE_CURRENCY_FIXED";

    public StoreCurrencyFixedException(String currency) {
        super(String.format(Constants.ERROR_MSG_STORE_CURRENCY_FIXED, currency), CODE);
    }
}
