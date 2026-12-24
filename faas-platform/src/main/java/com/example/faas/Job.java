package com.example.faas;

import java.time.Instant;

import com.example.faas.SandboxResult.Timings;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A job as stored in Redis.
 *
 * @param attempts how many times a worker has started it; above 1 means it ran again after a failure
 * @param startedAt when the latest attempt started
 * @param code null in lists, which leave out the source
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Job(String id, JobStatus status, int attempts, long timeoutSeconds, String workerId,
        Instant submittedAt, Instant startedAt, Instant finishedAt,
        String output, String error, Integer exitCode, Timings timings, String code) {
}
