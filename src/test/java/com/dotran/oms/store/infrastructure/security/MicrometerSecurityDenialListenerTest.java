package com.dotran.oms.store.infrastructure.security;

import com.dotran.oms.core.security.SecurityDenialListener.DenialReason;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerSecurityDenialListener")
class MicrometerSecurityDenialListenerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerSecurityDenialListener listener = new MicrometerSecurityDenialListener(registry);

    private double count(DenialReason reason) {
        return registry.get("store.security.denied").tag("reason", reason.name()).counter().count();
    }

    @Test
    @DisplayName("store.security.denied{reason}: 0 for every reason at the start, then one per denial")
    void counts() {
        for (DenialReason reason : DenialReason.values()) {
            assertThat(count(reason)).as(reason.name()).isZero();
        }
        listener.denied(DenialReason.MISSING_TOKEN, "GET", "/v1/store/merchants/x/stores/y/collections");
        listener.denied(DenialReason.MISSING_TOKEN, "POST", "/v1/store/other");
        listener.denied(DenialReason.INVALID_TOKEN, "GET", "/v1/store/x");

        assertThat(count(DenialReason.MISSING_TOKEN)).isEqualTo(2);
        assertThat(count(DenialReason.INVALID_TOKEN)).isEqualTo(1);
        assertThat(count(DenialReason.FORBIDDEN)).isZero();
        assertThat(count(DenialReason.KEYS_UNAVAILABLE)).isZero();
    }

    @Test
    @DisplayName("the reason is the only tag, never the path or method")
    void onlyTheReason() {
        listener.denied(DenialReason.FORBIDDEN, "GET", "/v1/store/admin/x");
        for (Meter meter : registry.getMeters()) {
            assertThat(meter.getId().getTags()).extracting(Tag::getKey).containsExactly("reason");
        }
    }
}
