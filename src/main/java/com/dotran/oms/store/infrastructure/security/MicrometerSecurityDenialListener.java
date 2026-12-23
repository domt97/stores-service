package com.dotran.oms.store.infrastructure.security;

import com.dotran.oms.core.security.SecurityDenialListener;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.EnumMap;
import java.util.Map;

/**
 * Counts the requests the security chains turn away: {@code store.security.denied{reason}}. The only tag is the reason
 * (MISSING_TOKEN, INVALID_TOKEN, FORBIDDEN, KEYS_UNAVAILABLE): never a path, id or user. Every reason is registered at
 * the start, so it reads 0 before its first denial.
 */
public class MicrometerSecurityDenialListener implements SecurityDenialListener {

    static final String DENIED = "store.security.denied";

    private final Map<DenialReason, Counter> denied = new EnumMap<>(DenialReason.class);

    public MicrometerSecurityDenialListener(MeterRegistry registry) {
        for (DenialReason reason : DenialReason.values()) {
            denied.put(reason, Counter.builder(DENIED).tag("reason", reason.name())
                    .description("Requests turned away by the security chains").register(registry));
        }
    }

    @Override
    public void denied(DenialReason reason, String method, String path) {
        denied.get(reason).increment();
    }
}
