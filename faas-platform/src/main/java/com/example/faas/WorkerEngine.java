package com.example.faas;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

@Component
public class WorkerEngine {

    private static final Logger log = LoggerFactory.getLogger(WorkerEngine.class);
    private static final int WORKERS = 4;

    private final ExecutorService pool = Executors.newFixedThreadPool(WORKERS);
    private final JobService jobService;
    private final Sandbox sandbox;

    public WorkerEngine(JobService jobService, Sandbox sandbox) {
        this.jobService = jobService;
        this.sandbox = sandbox;
    }

    @PostConstruct
    void start() {
        for (int i = 1; i <= WORKERS; i++) {
            int workerId = i;
            pool.submit(() -> loop(workerId));
        }
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
        try {
            // The sandbox must outlive the workers, so that it can remove their containers.
            pool.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void loop(int workerId) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                execute(jobService.takeJob(), workerId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                log.error("Worker {} could not process a job", workerId, e);
            }
        }
    }

    private void execute(Job job, int workerId) {
        job.setWorkerId(workerId);
        job.setStartedAt(Instant.now());
        job.setStatus(JobStatus.RUNNING);

        SandboxResult result;
        try {
            result = sandbox.run(job.getCode(), Duration.ofSeconds(job.getTimeoutSeconds()));
        } catch (SandboxException e) {
            log.error("Sandbox failure for job {}", job.getId(), e);
            result = new SandboxResult(JobStatus.FAILED, "", "The sandbox could not run this job", SandboxResult.Timings.NONE);
        }

        job.setOutput(result.output());
        job.setError(result.error());
        job.setTimings(result.timings());
        job.setFinishedAt(Instant.now());
        job.setExecutionTimeMs(Duration.between(job.getStartedAt(), job.getFinishedAt()).toMillis());
        // Last, so that nobody sees a finished job without its result.
        job.setStatus(result.status());
    }
}
