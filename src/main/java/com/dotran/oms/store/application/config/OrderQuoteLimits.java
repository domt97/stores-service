package com.dotran.oms.store.application.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * How many order quotes one instance runs at once (ADR 0011): 2 of the pool's 12 connections, beside at most 4 cart reads
 * ({@link CartItemsLimits}) and 4 imports ({@link ProductImportLimits}). order-service asks for the stores of a checkout
 * one after the other. Estimates, to be measured (open question 92).
 */
@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "app.order-quote")
@Validated
@Getter
@Setter
public class OrderQuoteLimits {

    /** Order quotes at once. */
    @Min(1)
    @Max(2)
    private int permits = 2;

    /**
     * How long a quote waits for a free permit; with the 2 s of the read it stays below the caller's 3 s. Not counted: the
     * wait for a connection (up to 20 s, with the permit held) when the pool is used up.
     */
    @NotNull
    @DurationMin
    @DurationMax(millis = 500)
    private Duration permitWait = Duration.ofMillis(400);
}
