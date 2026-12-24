package com.example.faas;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

/**
 * Runs one job in a new container that is thrown away afterwards.
 *
 * <p>The only thing taken from a request is the source code, which is sent on stdin. It never
 * reaches a command line, a file on the host or the container's settings.
 */
@Component
public class Sandbox {

    static final String LABEL = "faas.sandbox";
    /** Must match Runner.COMPILE_ERROR in the sandbox image. */
    private static final int COMPILE_ERROR = 120;
    /** The container ends itself this long after the job's limit, in case this process has died. */
    private static final int BACKSTOP_SECONDS = 10;

    private final SandboxProperties limits;

    public Sandbox(SandboxProperties limits) {
        this.limits = limits;
    }

    /** The time limit covers starting the container, compiling and running. */
    public SandboxResult run(String source, Duration limit) {
        String name = "faas-job-" + UUID.randomUUID();
        Process process;
        try {
            process = new ProcessBuilder(command(name, limit)).start();
        } catch (IOException e) {
            throw new SandboxException("Could not run the docker command", e);
        }
        try {
            Capture stdout = new Capture(process.getInputStream());
            Capture stderr = new Capture(process.getErrorStream());
            Thread.startVirtualThread(() -> send(source, process.getOutputStream()));

            CompletableFuture<?> exited = process.onExit();
            CompletableFuture<?> overflow = CompletableFuture.anyOf(stdout.overflowed, stderr.overflowed);
            boolean ended = waitForEither(exited, overflow, limit);
            boolean tooMuchOutput = overflow.isDone();
            if (!ended || tooMuchOutput) {
                remove(name);
                process.destroyForcibly();
                return tooMuchOutput
                        ? outputLimitExceeded(stdout)
                        : new SandboxResult(JobStatus.TIMEOUT, stdout.text(),
                                withReason("Time limit of " + limit.toSeconds() + " s exceeded", stderr.text()));
            }
            stdout.finish();
            stderr.finish();
            // The last output may arrive after the exit does.
            if (overflow.isDone()) {
                return outputLimitExceeded(stdout);
            }
            return result(name, process.exitValue(), stdout, stderr);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while running a job", e);
        } finally {
            process.destroyForcibly();
            Thread.startVirtualThread(() -> remove(name));
        }
    }

    private List<String> command(String name, Duration limit) {
        List<String> command = new ArrayList<>(List.of("docker", "run", "--interactive", "--pull", "never",
                "--name", name, "--label", LABEL,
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
        command.addAll(List.of(limits.image(), String.valueOf(limit.toSeconds() + BACKSTOP_SECONDS)));
        return command;
    }

    private SandboxResult result(String name, int exitCode, Capture stdout, Capture stderr) throws InterruptedException {
        // Docker uses 125-127 for its own failures and 137 for any kill, but a program can
        // also exit with those numbers. Only Docker's record of the container tells them apart.
        if (exitCode >= 125 && exitCode <= 127 || exitCode == 137) {
            String[] state = inspect(name);
            if (state == null || state[0].startsWith("0001-")) {
                throw new SandboxException("The container did not start: " + stderr.text().strip(), null);
            }
            if (Boolean.parseBoolean(state[1])) {
                return failed("Memory limit of " + limits.memory() + " exceeded", stdout, stderr);
            }
        }
        return switch (exitCode) {
            case 0 -> new SandboxResult(JobStatus.COMPLETED, stdout.text(), stderr.text().isEmpty() ? null : stderr.text());
            case COMPILE_ERROR -> failed("Compilation failed", stdout, stderr);
            default -> failed("Program ended with exit code " + exitCode, stdout, stderr);
        };
    }

    private static SandboxResult failed(String reason, Capture stdout, Capture stderr) {
        return new SandboxResult(JobStatus.FAILED, stdout.text(), withReason(reason, stderr.text()));
    }

    /** Leaves stderr out: closing the stream early makes the docker command complain there. */
    private SandboxResult outputLimitExceeded(Capture stdout) {
        return new SandboxResult(JobStatus.FAILED, stdout.text(),
                "Output limit of " + limits.maxOutputBytes() + " bytes exceeded");
    }

    private static String withReason(String reason, String stderr) {
        return stderr.isBlank() ? reason : reason + "\n" + stderr;
    }

    private static boolean waitForEither(CompletableFuture<?> exited, CompletableFuture<?> overflow, Duration limit)
            throws InterruptedException {
        try {
            CompletableFuture.anyOf(exited, overflow).get(limit.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (java.util.concurrent.TimeoutException e) {
            return false;
        } catch (java.util.concurrent.ExecutionException e) {
            throw new SandboxException("Could not read the job's output", e);
        }
    }

    private static void send(String source, OutputStream stdin) {
        try (stdin) {
            stdin.write(source.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // The container ended before reading everything; its exit code says why.
        }
    }

    /** Start time and whether the kernel killed it for memory, or null if there is no such container. */
    private static String[] inspect(String name) throws InterruptedException {
        try {
            Process process = new ProcessBuilder("docker", "inspect", "--format",
                    "{{.State.StartedAt}} {{.State.OOMKilled}}", name)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return process.waitFor() == 0 ? text.split(" ") : null;
        } catch (IOException e) {
            throw new SandboxException("Could not inspect the container", e);
        }
    }

    private static void remove(String name) {
        try {
            new ProcessBuilder("docker", "rm", "--force", name)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start().waitFor(30, TimeUnit.SECONDS);
        } catch (IOException e) {
            // The container's own time limit still ends it.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Collects a stream up to the limit, and signals as soon as there is more than that. */
    private final class Capture {
        final CompletableFuture<Void> overflowed = new CompletableFuture<>();
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private final Thread reader;

        Capture(InputStream in) {
            reader = Thread.startVirtualThread(() -> read(in));
        }

        private void read(InputStream in) {
            byte[] buffer = new byte[8192];
            try (in) {
                for (int n; (n = in.read(buffer)) != -1;) {
                    int room = limits.maxOutputBytes() - kept.size();
                    kept.write(buffer, 0, Math.min(n, room));
                    if (n > room) {
                        overflowed.complete(null);
                        return;
                    }
                }
            } catch (IOException e) {
                // Expected when the process is killed; what was read so far is kept.
            }
        }

        void finish() throws InterruptedException {
            reader.join(Duration.ofSeconds(5));
        }

        String text() {
            return kept.toString(StandardCharsets.UTF_8);
        }
    }
}
