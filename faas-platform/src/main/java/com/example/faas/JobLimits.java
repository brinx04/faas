package com.example.faas;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What a request may ask for, and how much is kept.
 *
 * @param queueCapacity how many jobs may be waiting or running at once
 * @param keepFinished how long a finished job, and an idempotency key, can be looked up
 */
@ConfigurationProperties("faas.jobs")
public record JobLimits(
        @DefaultValue("1000") int queueCapacity,
        @DefaultValue("100000") int maxCodeBytes,
        @DefaultValue("60") int maxTimeoutSeconds,
        @DefaultValue("24h") Duration keepFinished) {
}
