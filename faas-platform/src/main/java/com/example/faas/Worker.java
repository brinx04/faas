package com.example.faas;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import com.example.faas.JobStore.Claim;
import com.example.faas.Sandbox.Task;
import com.example.faas.SandboxException.NotStartedException;
import com.example.faas.SandboxResult.Timings;

import io.lettuce.core.RedisCommandExecutionException;

/** Takes jobs from Redis, runs them in sandboxes and records what happened. */
@Component
@ConditionalOnBooleanProperty(name = "faas.worker.enabled", matchIfMissing = true)
public class Worker implements MessageListener, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(Worker.class);
    /** Used if a wake-up message was missed. */
    private static final Duration LOOK_ANYWAY = Duration.ofMillis(500);
    /** One a second. Long enough for a restarted Redis to load its data, which it also reports as a refusal. */
    private static final int MAX_REFUSALS = 60;
    private static final Timings NOT_RUN = new Timings(null, null, null, null);

    /** New for each process, so that a restarted worker is never mistaken for the one that died. */
    private final String id = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final JobStore store;
    private final FunctionStore functions;
    private final Sandbox sandbox;
    private final WorkerProperties config;

    private final Map<Claim, FutureTask<SandboxResult>> running = new ConcurrentHashMap<>();
    private final Map<String, byte[]> builtClasses = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > 64;
        }
    });
    private final Semaphore wake = new Semaphore(0);
    private final ExecutorService slots = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(2);
    private volatile boolean started;
    private volatile boolean stopping;

    public Worker(JobStore store, FunctionStore functions, Sandbox sandbox, WorkerProperties config) {
        this.store = store;
        this.functions = functions;
        this.sandbox = sandbox;
        this.config = config;
    }

    @Override
    public void start() {
        started = true;
        try {
            store.createGroup();
        } catch (DataAccessException e) {
            log.warn("Redis is not available yet; the workers keep trying");
        }
        for (int i = 0; i < config.slots(); i++) {
            slots.submit(this::takeJobs);
        }
        long period = config.renewEvery().toMillis();
        timer.scheduleWithFixedDelay(this::renew, 0, period, TimeUnit.MILLISECONDS);
        // The first sweep waits a full lease, so that workers have had time to report.
        timer.scheduleWithFixedDelay(this::sweep, config.lease().toMillis(), config.lease().toMillis(), TimeUnit.MILLISECONDS);
        log.info("{} started with {} slots", id, config.slots());
    }

    /**
     * Stops taking jobs, and gives back the ones still running so another worker can start them at once.
     * As a lifecycle bean in the default, last phase this runs before Spring closes the Redis connection.
     */
    @Override
    public void stop() {
        started = false;
        stopping = true;
        wake.release(config.slots());
        running.values().forEach(task -> task.cancel(true));
        slots.shutdown();
        try {
            slots.awaitTermination(10, TimeUnit.SECONDS);
            timer.shutdownNow();
            timer.awaitTermination(5, TimeUnit.SECONDS);
            store.reportWorker(id, 0, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (DataAccessException e) {
            log.warn("Could not tell Redis that {} is leaving; it will be noticed", id);
        }
    }

    @Override
    public boolean isRunning() {
        return started;
    }

    @Override
    public void onMessage(org.springframework.data.redis.connection.Message message, byte[] pattern) {
        wake.release();
    }

    private void takeJobs() {
        while (!stopping) {
            try {
                Optional<Claim> claim = store.take(id, config.lease(), config.maxAttempts());
                if (claim.isPresent()) {
                    run(claim.get());
                } else {
                    wake.tryAcquire(LOOK_ANYWAY.toMillis(), TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                recoverFrom(e);
            }
        }
    }

    private void recoverFrom(RuntimeException problem) {
        log.warn("Could not take a job: {}", problem.toString());
        try {
            Thread.sleep(1_000);
            // Needed on first use, and again if Redis came back empty.
            store.createGroup();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (DataAccessException e) {
            // Redis is still away. The caller tries again.
        }
    }

    private void run(Claim claim) throws InterruptedException {
        FutureTask<SandboxResult> task = new FutureTask<>(() -> execute(claim));
        running.put(claim, task);
        try {
            if (stopping) {
                task.cancel(true);
            }
            Thread thread = Thread.startVirtualThread(task);
            SandboxResult result = task.get();
            thread.join();
            record(claim, result);
        } catch (CancellationException e) {
            if (stopping) {
                store.release(claim);
            } else {
                log.info("Stopped job {}: it was cancelled or belongs to another worker now", claim.jobId());
            }
        } catch (ExecutionException e) {
            // Not the user's fault. The lease is left to run out, which spaces out the attempts.
            log.error("Could not run job {}, attempt {}", claim.jobId(), claim.attempt(), e.getCause());
        } finally {
            running.remove(claim);
        }
    }

    private SandboxResult execute(Claim claim) {
        return switch (claim.kind()) {
            case RUN -> sandbox.run(Task.run(claim.content()), claim.limit(), id, e -> retrying(claim, e));
            case BUILD -> sandbox.run(Task.build(claim.content()), claim.limit(), id, e -> retrying(claim, e));
            case CALL -> {
                byte[] classes = classesOf(claim);
                if (classes == null) {
                    yield new SandboxResult(JobStatus.CANCELLED, "", "The function was deleted", null, NOT_RUN);
                }
                SandboxResult result = sandbox.run(Task.call(classes, claim.content()), claim.limit(), id,
                        e -> retrying(claim, e));
                yield result.status() != JobStatus.COMPLETED || Json.isValid(result.output()) ? result
                        : new SandboxResult(JobStatus.RUNTIME_ERROR, result.output(),
                                "The function must return JSON", result.exitCode(), result.timings());
            }
        };
    }

    private void retrying(Claim claim, NotStartedException problem) {
        log.warn("Trying a new sandbox for job {}, attempt {}. {}", claim.jobId(), claim.attempt(), problem.getMessage());
        try {
            store.countSandboxRetry(problem.step());
        } catch (DataAccessException e) {
            log.warn("Could not count that retry: {}", e.toString());
        }
    }

    /** A version never changes, so its classes can be kept. Null if the function has been deleted. */
    private byte[] classesOf(Claim claim) {
        String key = claim.owner() + "/" + claim.function() + ":" + claim.version();
        byte[] classes = builtClasses.get(key);
        if (classes == null) {
            classes = functions.classes(claim.owner(), claim.function(), claim.version());
            if (classes != null) {
                builtClasses.put(key, classes);
            }
        }
        return classes;
    }

    /**
     * Keeps trying while Redis is away: the result is worth more than this slot. If Redis is there but keeps
     * refusing this result, it gives up, and the job runs again until its attempts are used up.
     */
    private void record(Claim claim, SandboxResult result) throws InterruptedException {
        for (int refusals = 0; ; ) {
            try {
                if (!store.finish(claim, result)) {
                    log.info("Discarded a late result for job {}, attempt {}", claim.jobId(), claim.attempt());
                }
                return;
            } catch (DataAccessException e) {
                if (stopping) {
                    log.warn("Lost the result of job {}; it will run again", claim.jobId());
                    return;
                }
                if (e.getMostSpecificCause() instanceof RedisCommandExecutionException && ++refusals == MAX_REFUSALS) {
                    log.error("Gave up saving the result of job {}", claim.jobId(), e);
                    return;
                }
                log.warn("The result of job {} is waiting: {}", claim.jobId(), e.getMostSpecificCause().toString());
                Thread.sleep(1_000);
            }
        }
    }

    private void renew() {
        try {
            store.reportWorker(id, config.slots(), running.size());
        } catch (RuntimeException e) {
            log.warn("Could not report to Redis: {}", e.toString());
            return;
        }
        running.forEach((claim, task) -> {
            try {
                if (!task.isDone() && !store.renew(claim)) {
                    task.cancel(true);
                }
            } catch (RuntimeException e) {
                log.warn("Could not renew job {}: {}", claim.jobId(), e.toString());
            }
        });
    }

    /** Removes sandboxes whose worker has died, whichever worker that was. */
    private void sweep() {
        try {
            Set<String> alive = store.workersSeenWithin(config.lease());
            if (alive.contains(id)) {
                sandbox.removeOrphans(id, alive);
            }
        } catch (RuntimeException e) {
            log.warn("Could not look for leftover sandboxes: {}", e.toString());
        }
    }
}
