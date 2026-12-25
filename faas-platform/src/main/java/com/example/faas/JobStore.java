package com.example.faas;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisServerCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import com.example.faas.SandboxResult.Timings;

/**
 * All job and worker state. It lives only in Redis, and each change is one script, which Redis
 * runs as a single step.
 *
 * <p>Delivery is at least once: a job may run again if its worker disappears. Its result is
 * recorded once, because only the attempt that currently owns the job may write it.
 */
@Component
public class JobStore {

    static final String QUEUE = "faas:queue";
    static final String GROUP = "workers";
    static final String WAKE_CHANNEL = "faas:wake";
    private static final String JOBS = "faas:jobs:";
    private static final String ABANDONED = "faas:abandoned:";
    private static final String TOTALS = "faas:totals:";
    private static final String WORKERS = "faas:workers";
    private static final String SANDBOX_RETRIES = "faas:sandbox-retries";
    private static final int PREVIEW = 500;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SUBMIT = Scripts.unlessFull("submit", List.class);
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> TAKE = Scripts.always("take", List.class);
    private static final RedisScript<Long> RENEW = Scripts.always("renew", Long.class);
    private static final RedisScript<Long> FINISH = Scripts.always("finish", Long.class);
    private static final RedisScript<Long> RELEASE = Scripts.always("release", Long.class);
    private static final RedisScript<String> CANCEL = Scripts.always("cancel", String.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> STORAGE = Scripts.always("storage", List.class);
    private static final RedisScript<Long> TRIM = Scripts.always("trim", Long.class);
    private static final RedisScript<Long> REPORT = Scripts.always("report", Long.class);

    private final StringRedisTemplate redis;
    private final JobLimits limits;

    public JobStore(StringRedisTemplate redis, JobLimits limits) {
        this.redis = redis;
        this.limits = limits;
    }

    /**
     * One worker's right to run one attempt of a job.
     *
     * @param content the source code, or for a CALL its input
     */
    public record Claim(String jobId, String entry, String attempt, Job.Kind kind, String content, String owner,
            String function, String version, Duration limit, String workerId) {
    }

    /** @param created false if the idempotency key had been used for the same request before */
    public record Submission(String jobId, boolean created) {
    }

    // ---- Callers. An owner sees only its own jobs; those of others look as if they did not exist.

    public Submission submit(String owner, String code, long timeoutSeconds, String idempotencyKey) {
        return submit(owner, Job.Kind.RUN, code, "", "", timeoutSeconds, idempotencyKey);
    }

    /** @param version null for the latest version that is ready */
    public Submission call(String owner, String function, Integer version, String input, long timeoutSeconds,
            String idempotencyKey) {
        return submit(owner, Job.Kind.CALL, input, function, version == null ? "" : version.toString(), timeoutSeconds,
                idempotencyKey);
    }

    private Submission submit(String owner, Job.Kind kind, String content, String function, String version, long timeoutSeconds,
            String idempotencyKey) {
        List<String> args = new ArrayList<>(List.of(UUID.randomUUID().toString(), owner, String.valueOf(timeoutSeconds),
                idempotencyKey == null ? "" : idempotencyKey,
                sha256(String.join("\n", kind.name(), function, version, String.valueOf(timeoutSeconds), content)),
                kind.name(), content, function, version));
        args.addAll(limits.forAdding());
        List<?> reply = redis.execute(SUBMIT, List.of(), args.toArray());
        return switch ((String) reply.getFirst()) {
            case "ACCEPTED" -> new Submission((String) reply.get(1), true);
            case "EXISTING" -> new Submission((String) reply.get(1), false);
            case "NOT_READY" -> throw new FunctionNotReadyException(function);
            case "MISMATCH" -> throw new IdempotencyMismatchException();
            default -> throw refused((String) reply.getFirst());
        };
    }

    /** For the reasons that refusal() in common.lua gives. */
    static OverloadedException refused(String reason) {
        return new OverloadedException(switch (reason) {
            case "OWNER_FULL" -> "You already have as many waiting and running jobs as one key may have. Try again shortly.";
            case "FULL" -> "Too many jobs are waiting. Try again shortly.";
            case "STORAGE_FULL" -> "Storage is nearly full, so no new work is accepted. Try again later.";
            default -> throw new IllegalStateException(reason);
        });
    }

    public Optional<Job> find(String owner, String id) {
        Map<String, String> fields = redis.<String, String>opsForHash().entries("faas:job:" + id);
        return !owner.equals(fields.get("owner")) ? Optional.empty() : Optional.of(toJob(fields, true));
    }

    /** Newest first, without source code and with long output shortened. */
    public List<Job> recent(String owner, int count) {
        return read(redis.opsForZSet().reverseRange(JOBS + owner, 0, count - 1L));
    }

    /** Jobs that used up their attempts, newest first. */
    public List<Job> abandoned(String owner, int count) {
        return read(redis.opsForZSet().reverseRange(ABANDONED + owner, 0, count - 1L));
    }

    /** @return the job's status afterwards: CANCELLED, or how it had already ended; empty if unknown */
    public Optional<JobStatus> cancel(String owner, String id) {
        String status = redis.execute(CANCEL, List.of(), id, owner);
        trimIfPossible();
        return "UNKNOWN".equals(status) ? Optional.empty() : Optional.of(JobStatus.valueOf(status));
    }

    /** Cheaper than reading the whole job. Does not check the owner. */
    Optional<JobStatus> status(String id) {
        return Optional.ofNullable(redis.<String, String>opsForHash().get("faas:job:" + id, "status")).map(JobStatus::valueOf);
    }

    // ---- Workers

    /** Safe to call at any time, also after Redis has lost its data. */
    public void createGroup() {
        try {
            redis.execute((RedisCallback<Object>) c -> c.execute("XGROUP",
                    bytes("CREATE"), bytes(QUEUE), bytes(GROUP), bytes("0"), bytes("MKSTREAM")));
        } catch (DataAccessException e) {
            if (!String.valueOf(e.getMostSpecificCause().getMessage()).contains("BUSYGROUP")) {
                throw e;
            }
        }
    }

    public Optional<Claim> take(String workerId, Duration lease, int maxAttempts) {
        List<?> reply = redis.execute(TAKE, List.of(), workerId, String.valueOf(lease.toMillis()),
                String.valueOf(maxAttempts));
        if (reply == null || reply.size() < 9) { // an empty reply arrives as a list holding one null
            return Optional.empty();
        }
        return Optional.of(new Claim((String) reply.get(0), (String) reply.get(1), (String) reply.get(2),
                Job.Kind.valueOf((String) reply.get(5)), (String) reply.get(3), (String) reply.get(8),
                (String) reply.get(6), (String) reply.get(7),
                Duration.ofSeconds(Long.parseLong((String) reply.get(4))), workerId));
    }

    /** @return false if the job was cancelled or handed to another worker */
    public boolean renew(Claim claim) {
        return redis.execute(RENEW, List.of(), claim.jobId(), claim.entry(), claim.attempt(), claim.workerId()) == 1;
    }

    /** @return false if this attempt no longer owned the job, in which case nothing was written */
    public boolean finish(Claim claim, SandboxResult result) {
        List<String> args = new ArrayList<>(List.of(claim.jobId(), claim.entry(), claim.attempt(),
                result.status().name(), "output", result.output()));
        addField(args, "error", result.error());
        addField(args, "exitCode", result.exitCode());
        addField(args, "createMs", result.timings().create());
        addField(args, "startMs", result.timings().start());
        addField(args, "compileMs", result.timings().compile());
        addField(args, "runMs", result.timings().run());
        boolean saved = redis.execute(FINISH, List.of(), args.toArray()) == 1;
        trimIfPossible();
        return saved;
    }

    /** Deletes finished jobs that are too old, or the oldest ones if together they take up too much room. */
    public void trim() {
        long deleted;
        do {
            deleted = redis.execute(TRIM, List.of(), String.valueOf(limits.keepFinished().toMillis()),
                    String.valueOf(limits.finishedPercent()), String.valueOf(limits.finishedPercentPerKey()));
        } while (deleted >= 200);
    }

    /** For use after a change that has already been saved, and must not look as if it failed. */
    private void trimIfPossible() {
        try {
            trim();
        } catch (DataAccessException e) {
            // Trimmer does this again within seconds.
        }
    }

    /** Puts a job back at once because this worker is stopping. */
    public boolean release(Claim claim) {
        return redis.execute(RELEASE, List.of(), claim.jobId(), claim.entry(), claim.attempt()) == 1;
    }

    /** @param step what Docker was doing when the first sandbox failed: create or start */
    public void countSandboxRetry(String step) {
        redis.opsForHash().increment(SANDBOX_RETRIES, step, 1);
    }

    // ---- Worker presence

    /** @param running how many jobs it is running, or null when it is leaving */
    public void reportWorker(String workerId, int slots, Integer running) {
        if (running == null) {
            redis.opsForZSet().remove(WORKERS, workerId);
            redis.delete("faas:worker:" + workerId);
            return;
        }
        redis.execute(REPORT, List.of(), workerId, String.valueOf(slots), String.valueOf(running));
    }

    public Set<String> workersSeenWithin(Duration time) {
        double now = now();
        redis.opsForZSet().removeRangeByScore(WORKERS, 0, now - Duration.ofHours(1).toMillis());
        return Objects.requireNonNullElse(
                redis.opsForZSet().rangeByScore(WORKERS, now - time.toMillis(), Double.MAX_VALUE), new HashSet<>());
    }

    public record WorkerView(String id, int slots, int running) {
    }

    /**
     * @param yours about the caller's own jobs; everything else is about the whole service
     * @param sandboxRetries how often a sandbox had to be replaced because it did not start, by the step that failed
     */
    public record Metrics(Usage yours, long waiting, long running, List<WorkerView> workers, Storage storage,
            Map<String, Long> sandboxRetries) {
    }

    /** @param active waiting and running jobs */
    public record Usage(long active, long activeLimit, Map<String, Long> finished) {
    }

    /**
     * @param maxBytes 0 if Redis has no limit
     * @param finishedBytes the part used by finished jobs
     * @param acceptingWork false once so much is used that new jobs are refused
     */
    public record Storage(long usedBytes, long maxBytes, long finishedBytes, boolean acceptingWork) {
    }

    public Storage storage() {
        List<?> reply = redis.execute(STORAGE, List.of(), String.valueOf(limits.refuseAtPercent()));
        return new Storage((Long) reply.get(0), (Long) reply.get(1), (Long) reply.get(2), (Long) reply.get(3) == 0);
    }

    public Metrics metrics(String owner, Duration workerTimeout) {
        List<WorkerView> workers = new ArrayList<>();
        for (String id : workersSeenWithin(workerTimeout)) {
            Map<String, String> fields = redis.<String, String>opsForHash().entries("faas:worker:" + id);
            workers.add(new WorkerView(id, Integer.parseInt(fields.getOrDefault("slots", "0")),
                    Integer.parseInt(fields.getOrDefault("running", "0"))));
        }
        long all = Long.parseLong(Objects.requireNonNullElse(redis.opsForValue().get("faas:active-total"), "0"));
        Object active = redis.opsForHash().get("faas:active", owner);
        long running = workers.stream().mapToLong(WorkerView::running).sum();
        Map<String, Long> finished = new LinkedHashMap<>();
        Map<String, String> totals = redis.<String, String>opsForHash().entries(TOTALS + owner);
        for (JobStatus status : JobStatus.values()) {
            if (status.finished()) {
                finished.put(status.name(), Long.parseLong(totals.getOrDefault(status.name(), "0")));
            }
        }
        Map<String, String> retries = redis.<String, String>opsForHash().entries(SANDBOX_RETRIES);
        Map<String, Long> sandboxRetries = new LinkedHashMap<>();
        for (String step : List.of("create", "start")) {
            sandboxRetries.put(step, Long.parseLong(retries.getOrDefault(step, "0")));
        }
        return new Metrics(
                new Usage(active == null ? 0 : Long.parseLong((String) active), limits.activePerKey(), finished),
                Math.max(0, all - running), running, workers, storage(), sandboxRetries);
    }

    // ---- Helpers

    private List<Job> read(Collection<String> ids) {
        List<Job> jobs = new ArrayList<>();
        for (String id : ids) {
            Map<String, String> fields = redis.<String, String>opsForHash().entries("faas:job:" + id);
            if (!fields.isEmpty()) { // it may have been deleted since the ids were read
                jobs.add(toJob(fields, false));
            }
        }
        return jobs;
    }

    private static Job toJob(Map<String, String> f, boolean full) {
        Timings timings = new Timings(number(f, "createMs"), number(f, "startMs"), number(f, "compileMs"), number(f, "runMs"));
        Long exitCode = number(f, "exitCode");
        Job.Kind kind = Job.Kind.valueOf(f.get("kind"));
        Long version = number(f, "version");
        return new Job(f.get("id"), kind, f.get("function"), version == null ? null : version.intValue(), JobStatus.valueOf(f.get("status")), Integer.parseInt(f.get("attempts")),
                Long.parseLong(f.get("timeoutSeconds")), f.get("workerId"),
                time(f, "submittedAt"), time(f, "startedAt"), time(f, "finishedAt"),
                full ? f.get("output") : preview(f.get("output")), full ? f.get("error") : preview(f.get("error")),
                exitCode == null ? null : exitCode.intValue(), timings, full && kind != Job.Kind.CALL ? f.get("content") : null);
    }

    private static String preview(String text) {
        return text == null || text.length() <= PREVIEW ? text : text.substring(0, PREVIEW) + "...";
    }

    private static Long number(Map<String, String> fields, String name) {
        String value = fields.get(name);
        return value == null ? null : Long.valueOf(value);
    }

    private static Instant time(Map<String, String> fields, String name) {
        Long millis = number(fields, name);
        return millis == null ? null : Instant.ofEpochMilli(millis);
    }

    private static void addField(List<String> args, String name, Object value) {
        if (value != null) {
            args.add(name);
            args.add(value.toString());
        }
    }

    /** Redis's clock, so that machines with different clocks agree. */
    private double now() {
        return Objects.requireNonNull(redis.execute((RedisCallback<Long>) RedisServerCommands::time));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(text)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
