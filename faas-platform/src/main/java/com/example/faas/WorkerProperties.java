package com.example.faas;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param enabled whether this process runs jobs; the API does not need to
 * @param slots jobs run at the same time
 * @param lease a job whose worker has been silent this long is given to another worker
 * @param renewEvery how often a worker says it is alive; several must fit into one lease
 * @param maxAttempts starts allowed before a job is given up
 */
@ConfigurationProperties("faas.worker")
public record WorkerProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("4") int slots,
        @DefaultValue("10s") Duration lease,
        @DefaultValue("2s") Duration renewEvery,
        @DefaultValue("3") int maxAttempts) {
}
