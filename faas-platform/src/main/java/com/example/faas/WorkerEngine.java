package com.example.faas;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.io.*;
import java.time.Instant;
import java.util.concurrent.*;

@Component
public class WorkerEngine {

    private static final int WORKERS = 4;
    private final ExecutorService pool = Executors.newFixedThreadPool(WORKERS);

    private final JobService jobService;

    public WorkerEngine(JobService jobService) {
        this.jobService = jobService;
    }

    @PostConstruct
    public void start() {
        for (int i = 0; i < WORKERS; i++) {
            int workerId = i + 1;
            pool.submit(() -> loop(workerId));
        }
    }

    private void loop(int workerId) {
        while (true) {
            try {
                Job job = jobService.takeJob();
                execute(job, workerId);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private void execute(Job job, int workerId) {
        job.setWorkerId(workerId);
        job.setStatus(JobStatus.RUNNING);
        job.setStartedAt(Instant.now());
        jobService.update(job);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;

        try (PrintStream ps = new PrintStream(out)) {
            System.setOut(ps);
            System.setErr(ps);

            ExecutorService exec = Executors.newSingleThreadExecutor();
            Future<?> future = exec.submit(() -> JavaExecutor.run(job.getCode()));

            try {
                future.get(job.getTimeoutSeconds(), TimeUnit.SECONDS);
                job.setStatus(JobStatus.COMPLETED);
            } catch (TimeoutException e) {
                future.cancel(true);
                job.setStatus(JobStatus.TIMEOUT);
            } finally {
                exec.shutdownNow();
            }

        } catch (Exception e) {
            job.setStatus(JobStatus.FAILED);
            job.setError(e.toString());
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            job.setFinishedAt(Instant.now());
            job.setExecutionTimeMs(
                    job.getFinishedAt().toEpochMilli() - job.getStartedAt().toEpochMilli()
            );
            job.setOutput(out.toString());
            jobService.update(job);
        }
    }
}
