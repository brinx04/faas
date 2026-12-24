package com.example.faas;

import java.time.Instant;

import com.example.faas.SandboxResult.Timings;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A job as stored in Redis.
 *
 * @param attempts how many times a worker has started it; above 1 means it ran again after a failure
 * @param startedAt when the latest attempt started
 * @param function the function a BUILD or CALL is for, with its version; null for a RUN
 * @param code the source; null in lists and for calls
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Job(String id, Kind kind, String function, Integer version, JobStatus status, int attempts, long timeoutSeconds, String workerId,
        Instant submittedAt, Instant startedAt, Instant finishedAt,
        String output, String error, Integer exitCode, Timings timings, String code) {

    public enum Kind {
        /** Compile and run a program once. */
        RUN,
        /** Compile a function version, without running it. */
        BUILD,
        /** Call a built function version. */
        CALL
    }
}
