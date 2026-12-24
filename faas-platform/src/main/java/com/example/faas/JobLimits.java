package com.example.faas;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What a request may ask for, and how much is kept.
 *
 * @param queueCapacity how many jobs may be waiting or running at once
 * @param maxVersions function versions kept in all; they stay until their function is deleted
 * @param keepFinished how long a finished job, and an idempotency key, can be looked up
 */
@ConfigurationProperties("faas.jobs")
public record JobLimits(
        @DefaultValue("1000") int queueCapacity,
        @DefaultValue("100000") int maxCodeBytes,
        @DefaultValue("100000") int maxInputBytes,
        @DefaultValue("60") int maxTimeoutSeconds,
        @DefaultValue("200") int maxVersions,
        @DefaultValue("24h") Duration keepFinished) {

    static final int DEFAULT_TIMEOUT_SECONDS = 3;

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
