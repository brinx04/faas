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

import org.springframework.core.io.ClassPathResource;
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
    private static final String JOBS = "faas:jobs";
    private static final String ABANDONED = "faas:abandoned";
    private static final String TOTALS = "faas:totals";
    private static final String WORKERS = "faas:workers";
    private static final int PREVIEW = 500;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SUBMIT = RedisScript.of(new ClassPathResource("redis/submit.lua"), List.class);
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> TAKE = RedisScript.of(new ClassPathResource("redis/take.lua"), List.class);
    private static final RedisScript<Long> RENEW = RedisScript.of(new ClassPathResource("redis/renew.lua"), Long.class);
    private static final RedisScript<Long> FINISH = RedisScript.of(new ClassPathResource("redis/finish.lua"), Long.class);
    private static final RedisScript<Long> RELEASE = RedisScript.of(new ClassPathResource("redis/release.lua"), Long.class);
    private static final RedisScript<String> CANCEL = RedisScript.of(new ClassPathResource("redis/cancel.lua"), String.class);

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
    public record Claim(String jobId, String entry, String attempt, Job.Kind kind, String content, String function,
            String version, Duration limit, String workerId) {
    }

    /** @param created false if the idempotency key had been used for the same request before */
    public record Submission(String jobId, boolean created) {
    }

    // ---- Callers

    public Submission submit(String code, long timeoutSeconds, String idempotencyKey) {
        return submit(Job.Kind.RUN, code, "", "", timeoutSeconds, idempotencyKey);
    }

    /** @param version null for the latest version that is ready */
    public Submission call(String function, Integer version, String input, long timeoutSeconds, String idempotencyKey) {
        return submit(Job.Kind.CALL, input, function, version == null ? "" : version.toString(), timeoutSeconds,
                idempotencyKey);
    }

    private Submission submit(Job.Kind kind, String content, String function, String version, long timeoutSeconds,
            String idempotencyKey) {
        List<?> reply = redis.execute(SUBMIT, List.of(), UUID.randomUUID().toString(), String.valueOf(timeoutSeconds),
                String.valueOf(limits.queueCapacity()), idempotencyKey == null ? "" : idempotencyKey,
                sha256(String.join("\n", kind.name(), function, version, String.valueOf(timeoutSeconds), content)),
                keepSeconds(), kind.name(), content, function, version);
        return switch ((String) reply.getFirst()) {
            case "ACCEPTED" -> new Submission((String) reply.get(1), true);
            case "EXISTING" -> new Submission((String) reply.get(1), false);
            case "FULL" -> throw new QueueFullException();
            case "NOT_READY" -> throw new FunctionNotReadyException(function);
            default -> throw new IdempotencyMismatchException();
        };
    }

    public Optional<Job> find(String id) {
        Map<String, String> fields = redis.<String, String>opsForHash().entries("faas:job:" + id);
        return fields.isEmpty() ? Optional.empty() : Optional.of(toJob(fields, true));
    }

    /** Newest first, without source code and with long output shortened. */
    public List<Job> recent(int count) {
        return read(redis.opsForZSet().reverseRange(JOBS, 0, count - 1L));
    }

    /** Jobs that used up their attempts, newest first. */
    public List<Job> abandoned(int count) {
        return read(redis.opsForZSet().reverseRange(ABANDONED, 0, count - 1L));
    }

    /** @return the job's status afterwards: CANCELLED, or how it had already ended; empty if unknown */
    public Optional<JobStatus> cancel(String id) {
        String status = redis.execute(CANCEL, List.of(), id, keepSeconds());
        return "UNKNOWN".equals(status) ? Optional.empty() : Optional.of(JobStatus.valueOf(status));
    }

    /** Cheaper than reading the whole job. */
    public Optional<JobStatus> status(String id) {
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
                String.valueOf(maxAttempts), keepSeconds());
        if (reply == null || reply.size() < 8) { // an empty reply arrives as a list holding one null
            return Optional.empty();
        }
        return Optional.of(new Claim((String) reply.get(0), (String) reply.get(1), (String) reply.get(2),
                Job.Kind.valueOf((String) reply.get(5)), (String) reply.get(3), (String) reply.get(6), (String) reply.get(7),
                Duration.ofSeconds(Long.parseLong((String) reply.get(4))), workerId));
    }

    /** @return false if the job was cancelled or handed to another worker */
    public boolean renew(Claim claim) {
        return redis.execute(RENEW, List.of(), claim.jobId(), claim.entry(), claim.attempt(), claim.workerId()) == 1;
    }

    /** @return false if this attempt no longer owned the job, in which case nothing was written */
    public boolean finish(Claim claim, SandboxResult result) {
        List<String> args = new ArrayList<>(List.of(claim.jobId(), claim.entry(), claim.attempt(), keepSeconds(),
                result.status().name(), "output", result.output()));
        addField(args, "error", result.error());
        addField(args, "exitCode", result.exitCode());
        addField(args, "createMs", result.timings().create());
        addField(args, "startMs", result.timings().start());
        addField(args, "compileMs", result.timings().compile());
        addField(args, "runMs", result.timings().run());
        return redis.execute(FINISH, List.of(), args.toArray()) == 1;
    }

    /** Puts a job back at once because this worker is stopping. */
    public boolean release(Claim claim) {
        return redis.execute(RELEASE, List.of(), claim.jobId(), claim.entry(), claim.attempt()) == 1;
    }

    // ---- Worker presence

    /** @param running how many jobs it is running, or null when it is leaving */
    public void reportWorker(String workerId, int slots, Integer running) {
        if (running == null) {
            redis.opsForZSet().remove(WORKERS, workerId);
            redis.delete("faas:worker:" + workerId);
            return;
        }
        redis.opsForHash().putAll("faas:worker:" + workerId,
                Map.of("slots", String.valueOf(slots), "running", String.valueOf(running)));
        redis.expire("faas:worker:" + workerId, Duration.ofHours(1));
        redis.opsForZSet().add(WORKERS, workerId, now());
    }

    public Set<String> workersSeenWithin(Duration time) {
        double now = now();
        redis.opsForZSet().removeRangeByScore(WORKERS, 0, now - Duration.ofHours(1).toMillis());
        return Objects.requireNonNullElse(
                redis.opsForZSet().rangeByScore(WORKERS, now - time.toMillis(), Double.MAX_VALUE), new HashSet<>());
    }

    public record WorkerView(String id, int slots, int running) {
    }

    public record Metrics(long waiting, long running, Map<String, Long> finished, List<WorkerView> workers) {
    }

    public Metrics metrics(Duration workerTimeout) {
        List<WorkerView> workers = new ArrayList<>();
        for (String id : workersSeenWithin(workerTimeout)) {
            Map<String, String> fields = redis.<String, String>opsForHash().entries("faas:worker:" + id);
            workers.add(new WorkerView(id, Integer.parseInt(fields.getOrDefault("slots", "0")),
                    Integer.parseInt(fields.getOrDefault("running", "0"))));
        }
        long all = Objects.requireNonNullElse(redis.opsForStream().size(QUEUE), 0L);
        long running = workers.stream().mapToLong(WorkerView::running).sum();
        Map<String, Long> finished = new LinkedHashMap<>();
        Map<String, String> totals = redis.<String, String>opsForHash().entries(TOTALS);
        for (JobStatus status : JobStatus.values()) {
            if (status.finished()) {
                finished.put(status.name(), Long.parseLong(totals.getOrDefault(status.name(), "0")));
            }
        }
        return new Metrics(Math.max(0, all - running), running, finished, workers);
    }

    public boolean available() {
        try {
            return "PONG".equals(redis.execute((RedisCallback<String>) c -> c.ping()));
        } catch (DataAccessException e) {
            return false;
        }
    }

    // ---- Helpers

    private List<Job> read(Collection<String> ids) {
        List<Job> jobs = new ArrayList<>();
        for (String id : ids) {
            Map<String, String> fields = redis.<String, String>opsForHash().entries("faas:job:" + id);
            if (fields.isEmpty()) {
                // Its time was up, so drop it from the lists too.
                redis.opsForZSet().remove(JOBS, id);
                redis.opsForZSet().remove(ABANDONED, id);
            } else {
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

    private String keepSeconds() {
        return String.valueOf(limits.keepFinished().toSeconds());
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
