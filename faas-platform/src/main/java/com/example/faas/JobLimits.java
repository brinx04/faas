package com.example.faas;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** What a request may ask for, and how many jobs may wait. */
@ConfigurationProperties("faas.jobs")
public record JobLimits(
        @DefaultValue("1000") int queueCapacity,
        @DefaultValue("100000") int maxCodeBytes,
        @DefaultValue("60") int maxTimeoutSeconds,
        @DefaultValue("50") int maxBatch) {
}
