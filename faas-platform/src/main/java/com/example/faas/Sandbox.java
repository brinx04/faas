package com.example.faas;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.example.faas.SandboxException.NotStartedException;
import com.example.faas.SandboxResult.Timings;

import jakarta.annotation.PreDestroy;

/**
 * Runs one job in a new container that is thrown away afterwards.
 *
 * <p>The only things taken from a request are the source code and a call's input, which are sent on
 * stdin. They never reach a command line, a file on the host or the container's settings.
 */
@Component
public class Sandbox {

    private static final String GROUP_LABEL = "faas.sandbox";
    /** Names are faas.(worker).(random), so that a listing of names shows whose each one is. */
    private static final String PREFIX = "faas.";

    /** What the runner in the image sends before any user code runs. See Runner.java. */
    private static final int STARTED = 'S';
    private static final int READY = 'C';
    private static final int REJECTED = 'R';
    private static final int HEAP_FULL = 121;
    private static final int CONTAINERS_TO_TRY = 2;

    private static final Logger log = LoggerFactory.getLogger(Sandbox.class);

    private final SandboxProperties limits;
    private final ExecutorService cleanUp = Executors.newVirtualThreadPerTaskExecutor();
    /** Containers this process still looks after, from before they are created until they are removed. */
    private final Set<String> ours = ConcurrentHashMap.newKeySet();

    public Sandbox(SandboxProperties limits) {
        this.limits = limits;
    }

    /**
     * What a sandbox should do.
     *
     * @param mode one of the modes in Runner.java
     * @param stdin everything the runner reads
     * @param binary whether stdout is bytes, which the result then holds in Base64
     */
    public record Task(String mode, byte[] stdin, boolean binary) {

        public static Task run(String source) {
            return new Task("run", source.getBytes(StandardCharsets.UTF_8), false);
        }

        /** Compiles a function without running any of it. */
        public static Task build(String source) {
            return new Task("build", source.getBytes(StandardCharsets.UTF_8), true);
        }

        public static Task call(byte[] classes, String input) {
            byte[] in = input.getBytes(StandardCharsets.UTF_8);
            return new Task("call", ByteBuffer.allocate(4 + classes.length + in.length)
                    .putInt(classes.length).put(classes).put(in).array(), false);
        }
    }

    /**
     * @param limit time for the program itself, not counting the container's start or compiling
     * @param workerId recorded on the container, so that others can remove it if this worker dies
     */
    public SandboxResult run(Task task, Duration limit, String workerId) {
        return run(task, limit, workerId, notStarted -> { });
    }

    /**
     * Docker sometimes hangs, so a container that does not start is replaced once. This cannot run anything
     * twice: the runner gets the code only after it has said that it started.
     *
     * @param onRetry told why the first container is being replaced
     */
    public SandboxResult run(Task task, Duration limit, String workerId, Consumer<NotStartedException> onRetry) {
        for (int container = 1; ; container++) {
            try {
                return runOnce(task, limit, workerId);
            } catch (NotStartedException e) {
                if (container == CONTAINERS_TO_TRY) {
                    throw e;
                }
                onRetry.accept(e);
            }
        }
    }

    private SandboxResult runOnce(Task task, Duration limit, String workerId) {
        String name = PREFIX + workerId + "." + UUID.randomUUID();
        ours.add(name);
        Attempt attempt = new Attempt(name, task, limit);
        try {
            return attempt.run();
        } catch (IOException e) {
            throw new SandboxException("Could not run the docker command", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while running a job", e);
        } finally {
            cleanUp.submit(() -> {
                attempt.waitUntilCreated();
                if (remove(name)) {
                    ours.remove(name);
                }
            });
        }
    }

    /** Removes containers whose worker is gone, and any of this worker's own that it failed to remove. */
    public void removeOrphans(String workerId, Set<String> liveWorkers) {
        String listing;
        try {
            Process process = new ProcessBuilder(limits.docker(), "ps", "--all", "--no-trunc",
                    "--filter", "label=" + GROUP_LABEL + "=" + limits.group(),
                    "--format", "{{.Names}}")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            listing = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new SandboxException("Could not list containers", e);
        }
        for (String name : listing.lines().toList()) {
            String[] parts = name.split("\\.");
            String owner = parts.length == 3 ? parts[1] : "";
            boolean inUse = owner.equals(workerId) ? ours.contains(name) : liveWorkers.contains(owner);
            if (!inUse && remove(name)) {
                log.info("Removed leftover sandbox {} of {}", name, owner);
            }
        }
    }

    private final class Attempt {
        private final String name;
        private final Task task;
        private final Duration limit;
        private volatile Process creating;
        private final long[] stageEnds = new long[5];
        private int stages;
        private Capture stdout;
        private Capture stderr;
        private Integer exitCode;

        Attempt(String name, Task task, Duration limit) {
            this.name = name;
            this.task = task;
            this.limit = limit;
        }

        SandboxResult run() throws IOException, InterruptedException {
            stageDone();
            // Creating is a separate step, so that the clean-up can wait for it and never
            // runs before there is a container to remove.
            create();
            stageDone();

            Process process = new ProcessBuilder(limits.docker(), "start", "--attach", "--interactive", name).start();
            try {
                stdout = new Capture(process.getInputStream(), 2, task.binary() ? limits.maxClassBytes() : limits.maxOutputBytes());
                stderr = new Capture(process.getErrorStream(), 0, limits.maxOutputBytes());
                return follow(process);
            } finally {
                process.destroyForcibly();
            }
        }

        private SandboxResult follow(Process process) throws IOException, InterruptedException {
            int first = within(limits.startLimit(), stdout.signals.get(0));
            if (first != STARTED) {
                process.destroyForcibly(); // otherwise its stderr would stay open
                stderr.finish();
                throw new NotStartedException("start", first == NOTHING_YET ? tookTooLong() : stderr.text().strip());
            }
            stageDone();

            Thread.startVirtualThread(() -> send(process.getOutputStream()));
            int compiled = within(limits.compileLimit(), stdout.signals.get(1));
            stageDone();
            if (compiled == NOTHING_YET) {
                return result(JobStatus.COMPILE_ERROR, "Compiling took longer than " + limits.compileLimit().toSeconds() + " s");
            }
            if (compiled == REJECTED) {
                stderr.finish();
                return result(JobStatus.COMPILE_ERROR, withStderr("Compilation failed"));
            }
            if (compiled != READY) {
                if (killedForMemory()) {
                    return result(JobStatus.OUT_OF_MEMORY, "Memory limit of " + limits.memory() + " exceeded while compiling");
                }
                throw new SandboxException("The container ended while compiling: " + stderr.text().strip(), null);
            }

            CompletableFuture<Void> overflow = new CompletableFuture<>();
            stdout.overflowed.thenRun(() -> overflow.complete(null));
            stderr.overflowed.thenRun(() -> overflow.complete(null));
            boolean ended = within(limit, CompletableFuture.anyOf(process.onExit(), overflow).thenApply(x -> 0)) == 0;
            if (ended && !overflow.isDone()) {
                stdout.finish();
                stderr.finish();
            }
            stageDone();
            if (overflow.isDone()) {
                // stderr is left out: closing a stream early makes the docker command complain there.
                return result(JobStatus.OUTPUT_LIMIT, (task.binary() ? "Class size limit of " + limits.maxClassBytes() : "Output limit of " + limits.maxOutputBytes())
                        + " bytes exceeded");
            }
            if (!ended) {
                return result(JobStatus.TIMEOUT, withStderr("Time limit of " + limit.toSeconds() + " s exceeded"));
            }
            exitCode = process.exitValue();
            if (exitCode == 0) {
                return result(JobStatus.COMPLETED, stderr.text().isEmpty() ? null : stderr.text());
            }
            // A kernel memory kill has no exit code of its own, so ask Docker about every failure.
            if (killedForMemory()) {
                return result(JobStatus.OUT_OF_MEMORY, "Memory limit of " + limits.memory() + " exceeded");
            }
            // The runner uses this code when the Java heap is full. A program could fake it, but only for itself.
            return exitCode == HEAP_FULL
                    ? result(JobStatus.OUT_OF_MEMORY, withStderr("Java heap limit exceeded"))
                    : result(JobStatus.RUNTIME_ERROR, withStderr("Program ended with exit code " + exitCode));
        }

        private void create() throws IOException, InterruptedException {
            Process process = new ProcessBuilder(createCommand()).redirectErrorStream(true).start();
            creating = process;
            process.getOutputStream().close();
            if (!process.waitFor(limits.startLimit().toMillis(), TimeUnit.MILLISECONDS)) {
                throw new NotStartedException("create", tookTooLong());
            }
            if (process.exitValue() != 0) {
                String message = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                throw new NotStartedException("create", message.strip());
            }
        }

        private String tookTooLong() {
            return "no answer from Docker within " + limits.startLimit().toMillis() + " ms";
        }

        /** Interrupting a job does not interrupt Docker, which may still be creating the container. */
        void waitUntilCreated() {
            try {
                if (creating != null && !creating.waitFor(60, TimeUnit.SECONDS)) {
                    creating.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private List<String> createCommand() {
            // The container ends itself after this long, in case this process has died.
            Duration backstop = limits.startLimit().plus(limits.compileLimit()).plus(limit).plusSeconds(10);
            List<String> command = new ArrayList<>(List.of(limits.docker(), "create", "--interactive", "--pull", "never",
                    "--name", name,
                    "--label", GROUP_LABEL + "=" + limits.group(),
                    "--network", "none",
                    "--read-only", "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=16m",
                    "--user", "65534:65534",
                    "--cap-drop", "ALL",
                    "--security-opt", "no-new-privileges",
                    "--ipc", "none",
                    "--cpus", limits.cpus(),
                    "--memory", limits.memory(), "--memory-swap", limits.memory(),
                    "--pids-limit", String.valueOf(limits.processes()),
                    "--ulimit", "nofile=256:256", "--ulimit", "core=0:0",
                    // Otherwise Docker would also write all output to the host's disk.
                    "--log-driver", "none"));
            if (!limits.runtime().isBlank()) {
                command.addAll(List.of("--runtime", limits.runtime()));
            }
            command.addAll(List.of(limits.image(), String.valueOf(backstop.toSeconds()), task.mode()));
            return command;
        }

        private void send(OutputStream stdin) {
            try (stdin) {
                stdin.write(task.stdin());
            } catch (IOException e) {
                // The container ended before reading everything; the missing signal shows that.
            }
        }

        private boolean killedForMemory() throws IOException, InterruptedException {
            Process process = new ProcessBuilder(limits.docker(), "inspect", "--format", "{{.State.OOMKilled}}", name)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String answer = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (process.waitFor() != 0) {
                // Something else removed it, so its exit code says nothing about the program.
                throw new SandboxException("The container disappeared", null);
            }
            return answer.equals("true");
        }

        private String withStderr(String reason) {
            String text = stderr.text();
            return text.isBlank() ? reason : reason + "\n" + text;
        }

        private void stageDone() {
            stageEnds[stages++] = System.nanoTime();
        }

        private Long stageMillis(int stage) {
            return stages > stage ? TimeUnit.NANOSECONDS.toMillis(stageEnds[stage] - stageEnds[stage - 1]) : null;
        }

        private SandboxResult result(JobStatus status, String error) {
            return new SandboxResult(status, task.binary() ? stdout.base64() : stdout.text(), error, exitCode,
                    new Timings(stageMillis(1), stageMillis(2), stageMillis(3), stageMillis(4)));
        }
    }

    private static final int NOTHING_YET = -2;

    /** The future's value, or NOTHING_YET if the time passes first. */
    private static int within(Duration time, Future<Integer> future) throws InterruptedException {
        try {
            return future.get(time.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return NOTHING_YET;
        } catch (ExecutionException e) {
            throw new SandboxException("Could not follow the container", e);
        }
    }

    private boolean remove(String name) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                Process process = new ProcessBuilder(limits.docker(), "rm", "--force", name)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    return true;
                }
                Thread.sleep(1_000);
            } catch (IOException e) {
                log.debug("docker rm could not run", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        log.warn("Could not remove container {}; the next sweep tries again", name);
        return false;
    }

    /** Lets clean-ups that have begun finish before the process ends. */
    @PreDestroy
    void close() {
        cleanUp.close();
    }

    /** Collects a stream up to the limit, and signals as soon as there is more than that. */
    private final class Capture {
        static final int ENDED = -1;

        /** The first bytes, which belong to the runner and not to the program; ENDED if the stream ends first. */
        final List<CompletableFuture<Integer>> signals = new ArrayList<>();
        final CompletableFuture<Void> overflowed = new CompletableFuture<>();
        private final int limit;
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private final Thread reader;

        Capture(InputStream in, int signalCount, int limit) {
            this.limit = limit;
            for (int i = 0; i < signalCount; i++) {
                signals.add(new CompletableFuture<>());
            }
            reader = Thread.startVirtualThread(() -> read(in));
        }

        private void read(InputStream in) {
            byte[] buffer = new byte[8192];
            try (in) {
                for (CompletableFuture<Integer> signal : signals) {
                    signal.complete(in.read());
                }
                for (int n; (n = in.read(buffer)) != -1;) {
                    if (!keep(buffer, n)) {
                        overflowed.complete(null);
                        return;
                    }
                }
            } catch (IOException e) {
                // Expected when the process is killed; what was read so far is kept.
            } finally {
                signals.forEach(signal -> signal.complete(ENDED));
            }
        }

        private synchronized boolean keep(byte[] buffer, int n) {
            int room = limit - kept.size();
            kept.write(buffer, 0, Math.min(n, room));
            return n <= room;
        }

        void finish() throws InterruptedException {
            reader.join(Duration.ofSeconds(5));
        }

        synchronized String base64() {
            return Base64.getEncoder().encodeToString(kept.toByteArray());
        }

        synchronized String text() {
            return kept.toString(StandardCharsets.UTF_8);
        }
    }
}
