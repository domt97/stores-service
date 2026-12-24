package com.dotran.oms.store.application.repository;

import com.dotran.oms.core.domain.id.UserId;

/** How many merchants each account has registered (BR-MER-11). */
public interface MerchantRegistrationCounterRepository {

    /**
     * Counts one more registration of this user, in the caller's transaction (its rollback gives the place back). Another
     * registration of the same user waits until that transaction ends.
     *
     * @return false, and nothing written, when the user already has {@code max}
     */
    boolean countOne(UserId user, int max);
}
