package com.example.faas;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What a request may ask for, and how much is kept.
 *
 * @param queueCapacity how many jobs may be waiting or running at once
 * @param activePerKey how many of them may belong to the owner of one API key
 * @param inQueuePerKey how many of one owner's jobs may be running or next in line; the rest wait behind other owners.
 *     Keep it below the number of worker slots, so that one owner always leaves a slot for the others
 * @param versionsPerKey function versions one owner may keep; they stay until their function is deleted
 * @param keepFinished how long a finished job, and its idempotency key, can be looked up
 * @param finishedPercent share of Redis's memory limit that finished jobs may use; the oldest are deleted first
 * @param finishedPercentPerKey the same for the jobs of one owner
 * @param refuseAtPercent new work is refused once this share is used, which leaves room for the results of running jobs
 */
@ConfigurationProperties("faas.jobs")
public record JobLimits(
        @DefaultValue("1000") int queueCapacity,
        @DefaultValue("100") int activePerKey,
        @DefaultValue("3") int inQueuePerKey,
        @DefaultValue("20") int versionsPerKey,
        @DefaultValue("100000") int maxCodeBytes,
        @DefaultValue("100000") int maxInputBytes,
        @DefaultValue("60") int maxTimeoutSeconds,
        @DefaultValue("1h") Duration keepFinished,
        @DefaultValue("40") int finishedPercent,
        @DefaultValue("10") int finishedPercentPerKey,
        @DefaultValue("75") int refuseAtPercent) {

    static final int DEFAULT_TIMEOUT_SECONDS = 3;

    /** In the order the scripts that add jobs expect them. */
    List<String> forAdding() {
        return List.of(String.valueOf(queueCapacity), String.valueOf(activePerKey), String.valueOf(refuseAtPercent),
                String.valueOf(inQueuePerKey));
    }

    String checkCode(Object value) {
        if (!(value instanceof String code) || code.isBlank()) {
            throw new InvalidJobException("code must be text and not empty");
        }
        return checkSize("code", code, maxCodeBytes);
    }

    String checkInput(String json) {
        if (!Json.isValid(json)) {
            throw new InvalidJobException("The input must be JSON");
        }
        return checkSize("The input", json, maxInputBytes);
    }

    long checkTimeout(Object value) {
        if ((value instanceof Integer || value instanceof Long)
                && ((Number) value).longValue() >= 1 && ((Number) value).longValue() <= maxTimeoutSeconds) {
            return ((Number) value).longValue();
        }
        throw new InvalidJobException("timeoutSeconds must be a whole number from 1 to " + maxTimeoutSeconds);
    }

    static String checkKey(String idempotencyKey) {
        if (idempotencyKey != null && !idempotencyKey.matches("[\\x21-\\x7e]{1,200}")) {
            throw new InvalidJobException("Idempotency-Key must be 1 to 200 visible ASCII characters");
        }
        return idempotencyKey;
    }

    private static String checkSize(String name, String text, int max) {
        if (text.getBytes(StandardCharsets.UTF_8).length > max) {
            throw new InvalidJobException(name + " must be at most " + max + " bytes");
        }
        return text;
    }
}
