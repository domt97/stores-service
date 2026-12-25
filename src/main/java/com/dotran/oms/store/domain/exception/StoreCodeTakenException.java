package com.dotran.oms.store.domain.exception;

import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.store.common.constants.Constants;

/** Another store of the merchant has this code (BR-STO-01, capitals compared): 409, nothing written. */
public class StoreCodeTakenException extends BusinessException {

    public static final String CODE = "STORE_CODE_TAKEN";

    public StoreCodeTakenException() {
        super(Constants.ERROR_MSG_STORE_CODE_TAKEN, CODE);
    }
}
