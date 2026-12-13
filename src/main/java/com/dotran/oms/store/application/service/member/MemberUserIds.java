package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import lombok.experimental.UtilityClass;

/**
 * The user ids a member row may carry: {@link UserId#isValid} (1–255 characters, no control character) and no unpaired
 * surrogate (a valid pair, read as one code point, is fine): exactly what order-service's MerchantMemberMapping
 * accepts, which would dead-letter the snapshot otherwise. oms-core's check (and so the token's {@code sub} check) lets
 * an unpaired surrogate through. Never echoes the value.
 */
@UtilityClass
public class MemberUserIds {

    public static final String INVALID = "Invalid user id";

    public static boolean valid(String value) {
        // codePoints() keeps a lone or reversed half as its own surrogate value; a valid pair becomes one code point.
        return UserId.isValid(value) && value.codePoints().noneMatch(c -> c >= Character.MIN_SURROGATE
                && c <= Character.MAX_SURROGATE);
    }

    /** The checked id, or a 400 ({@link ValidationException}) without the value. */
    public static UserId require(String value) {
        if (!valid(value)) {
            throw new ValidationException(INVALID);
        }
        return UserId.of(value);
    }
}
