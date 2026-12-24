package com.example.faas;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
public class Job {

    private String id = UUID.randomUUID().toString();
    private String code;
    private volatile JobStatus status = JobStatus.PENDING;

    private Integer workerId;
    private final Instant submittedAt = Instant.now();
    private Instant startedAt;
    private Instant finishedAt;

    private long executionTimeMs;
    private SandboxResult.Timings timings;
    private long timeoutSeconds;

    private String output;
    private String error;

    public Job(String code, long timeoutSeconds) {
        this.code = code;
        this.timeoutSeconds = timeoutSeconds;
    }
}
