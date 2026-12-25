package com.dotran.oms.store.domain.valueobject;

import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.core.exception.ValidationException;
import java.util.Currency;
import java.util.Locale;
import java.util.regex.Pattern;
import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.store.domain.model.BusinessHour;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

@Getter
@Builder(toBuilder = true)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class StoreConfig {

    private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Za-z]{3}");

    private final boolean autoAcceptOrder;
    private final boolean allowPreOrder;
    private final LocalTime openingTime;
    private final LocalTime closingTime;
    private final String timeZone;
    private final String currency;
    private final Integer preparationTimeMinutes;
    private final Integer maxOrdersPerDay;

    /**
     * The settings of a new store: the currency must be real money (ISO 4217, with minor units defined) and is kept in
     * capitals. Checked here and never in the builder: rows read from the database use that, and a store with an old bad
     * value must still open.
     */
    public StoreConfig forNewStore() {
        String code = capitals(currency);
        if (code == null || !isMoney(code)) {
            throw new ValidationException(Constants.ERROR_MSG_STORE_CURRENCY_INVALID);
        }
        return toBuilder().currency(code).build();
    }

    /** The currency every price of the store is in (BR-STO-09), or a 400 when its settings do not hold a usable one. */
    public static String priceCurrency(String storedCurrency) {
        String code = capitals(storedCurrency);
        if (code == null) {
            throw new ValidationException(Constants.ERROR_MSG_STORE_WITHOUT_CURRENCY);
        }
        return code;
    }

    /** Trimmed, in capitals; null unless it is three ASCII letters (checked first: {@code toUpperCase} turns ı into I). */
    public static String capitals(String currency) {
        String code = currency == null ? "" : currency.trim();
        return CURRENCY_CODE.matcher(code).matches() ? code.toUpperCase(Locale.ROOT) : null;
    }

    private static boolean isMoney(String code) {
        try {
            return Currency.getInstance(code).getDefaultFractionDigits() >= 0;   // -1: XXX, gold, …
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public StoreConfig withUpdated(Boolean autoAcceptOrder,
                                   Boolean allowPreOrder,
                                   LocalTime openingTime,
                                   LocalTime closingTime,
                                   String timeZone,
                                   String currency,
                                   Integer preparationTimeMinutes,
                                   Integer maxOrdersPerDay) {
        if (null != openingTime && null != closingTime) {
            if (openingTime.isAfter(closingTime) || openingTime.equals(closingTime)) {
                throw new BusinessException("Opening time must be before closing time");
            }
        }
        return StoreConfig.builder()
                .autoAcceptOrder(autoAcceptOrder)
                .allowPreOrder(allowPreOrder)
                .openingTime(openingTime)
                .closingTime(closingTime)
                .timeZone(timeZone)
                .currency(currency)
                .preparationTimeMinutes(preparationTimeMinutes)
                .maxOrdersPerDay(maxOrdersPerDay)
                .build();
    }

    public boolean isOpen(Instant now, List<BusinessHour> hours) {
        ZonedDateTime local = now.atZone(ZoneId.of(timeZone));
        DayOfWeek day = local.getDayOfWeek();
        LocalTime current = local.toLocalTime();

        return hours.stream()
                .filter(h -> h.getDayOfWeek() == day)
                .findFirst()
                .map(h -> h.isOpen(current))
                .orElse(false);
    }
}
