package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Runs real hostile and ordinary jobs through the queue and the workers. */
@SpringBootTest
class JobIsolationTests {

    private static final String ME = "me";

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        TestRedis.configure(registry);
    }

    @BeforeAll
    static void buildSandbox() throws Exception {
        SandboxContainers.buildImage();
    }

    @Autowired
    JobStore store;

    @Autowired
    Sandbox sandbox;

    private static String program(String body) {
        return "public class Main { public static void main(String[] args) throws Exception { " + body + " } }";
    }

    private Job await(String id) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(120));
        while (Instant.now().isBefore(deadline)) {
            Job job = store.find(ME, id).orElseThrow();
            if (job.status().finished()) {
                return job;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("job did not finish");
    }

    private String submit(String code, long timeoutSeconds) {
        return store.submit(ME, code, timeoutSeconds, null).jobId();
    }

    private Job run(String body, long timeoutSeconds) throws InterruptedException {
        return await(submit(program(body), timeoutSeconds));
    }

    @Test
    void jobsRunningTogetherKeepTheirOwnOutput() throws Exception {
        Map<String, String> expected = new LinkedHashMap<>();
        for (int i = 0; i < 20; i++) {
            expected.put(submit(program("System.out.println(\"job-" + i + "\");"), 20), "job-" + i);
        }
        List<String> wrong = new ArrayList<>();
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            Job job = await(entry.getKey());
            if (job.status() != JobStatus.COMPLETED || !entry.getValue().equals(String.valueOf(job.output()).strip())) {
                wrong.add(entry.getValue() + " -> " + job.status() + " " + job.output());
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    void compileErrorIsReportedAsOne() throws Exception {
        Job job = await(submit("public class Main { void broken( }", 20));
        assertThat(job.status()).isEqualTo(JobStatus.COMPILE_ERROR);
        assertThat(job.error()).contains("Compilation failed").contains("Main.java:1").doesNotContain("ClassNotFound");
    }

    @Test
    void compileErrorOnAVeryLongLineIsStillACompileError() throws Exception {
        Job job = run("int x = 0; " + "x++;".repeat(24_000), 20);
        assertThat(job.status()).isEqualTo(JobStatus.COMPILE_ERROR);
        assertThat(job.error()).startsWith("Compilation failed").contains("too large");
    }

    @Test
    void programCannotPassItselfOffAsACompileError() throws Exception {
        Job job = run("System.out.print(\"R\"); System.out.flush(); System.exit(120);", 20);
        assertThat(job.error()).startsWith("Program ended with exit code 120");
        assertThat(job.output()).isEqualTo("R");
    }

    @Test
    void kernelMemoryKillIsReportedAsMemory() throws Exception {
        // Empty files use kernel memory that belongs to the container, not Java heap.
        Job job = run("for (int i = 0;; i++) new java.io.File(\"/tmp/f\" + i).createNewFile();", 40);
        assertThat(job.error()).startsWith("Memory limit of 256m exceeded");
    }

    @Test
    void timeLimitCoversOnlyTheProgramItself() throws Exception {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            ids.add(submit(program("System.out.print(\"hi\");"), 1));
        }
        for (String id : ids) {
            assertThat(await(id).status()).isEqualTo(JobStatus.COMPLETED);
        }
    }

    @Test
    void containersAreRemovedHoweverEarlyTheLimitPasses() throws Exception {
        for (int i = 0; i < 12; i++) {
            // The real worker removes the containers of workers that do not report.
            store.reportWorker("worker-test", 1, 1);
            sandbox.run(Sandbox.Task.run(program("while (true) {}")), Duration.ofMillis(1), "worker-test");
        }
        store.reportWorker("worker-test", 1, null);
        assertThat(SandboxContainers.existing()).isEmpty();
    }

    @Test
    void runningSandboxOfADeadWorkerIsRemovedAndALiveOnesIsKept() throws Exception {
        // The application under test sweeps too, so it must see this worker as alive.
        store.reportWorker("worker-alive", 1, 1);
        String dead = SandboxContainers.startEndless("worker-dead");
        String alive = SandboxContainers.startEndless("worker-alive");
        try {
            sandbox.removeOrphans("worker-me", Set.of("worker-me", "worker-alive"));
            assertThat(SandboxContainers.isRunning(dead)).isFalse();
            assertThat(SandboxContainers.isRunning(alive)).isTrue();
        } finally {
            store.reportWorker("worker-alive", 1, null);
            sandbox.removeOrphans("worker-me", Set.of("worker-me"));
        }
        assertThat(SandboxContainers.existing()).isEmpty();
    }

    @Test
    void cancellingARunningJobStopsItsContainer() throws Exception {
        String id = submit(program("while (true) {}"), 60);
        for (int i = 0; i < 200 && (store.find(ME, id).orElseThrow().status() != JobStatus.RUNNING
                || SandboxContainers.names().isEmpty()); i++) {
            Thread.sleep(50);
        }
        assertThat(store.cancel(ME, id)).contains(JobStatus.CANCELLED);
        assertThat(SandboxContainers.existing()).isEmpty();
        assertThat(store.find(ME, id).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void userExceptionKeepsItsMessage() throws Exception {
        Job job = run("throw new IllegalStateException(\"my message\");", 20);
        assertThat(job.status()).isEqualTo(JobStatus.RUNTIME_ERROR);
        assertThat(job.error()).contains("IllegalStateException: my message").doesNotContain("InvocationTargetException");
    }

    @Test
    void timedOutCodeStopsRunning() throws Exception {
        assertThat(run("while (true) {}", 3).status()).isEqualTo(JobStatus.TIMEOUT);
        long busy = Thread.getAllStackTraces().values().stream()
                .filter(stack -> stack.length > 0 && stack[0].getClassName().equals("Main")).count();
        assertThat(busy).as("user code still running inside the server").isZero();
        assertThat(SandboxContainers.existing()).as("sandbox containers left behind").isEmpty();
    }

    @Test
    void jobCannotSeeTheServersFilesOrEnvironment() throws Exception {
        String serverFile = java.nio.file.Path.of("pom.xml").toAbsolutePath().toString().replace("\\", "\\\\");
        Job job = run("System.out.println(new java.io.File(\"" + serverFile + "\").exists() + \" \" + System.getProperty(\"user.name\")"
                + " + \" \" + System.getenv().containsKey(\"JAVA_TEST_CANARY\") + \" \" + System.getProperty(\"java.class.path\").contains(\"spring\"));", 20);
        assertThat(job.output()).startsWith("false ").endsWith("false false\n").doesNotContain(System.getProperty("user.name"));
    }

    @Test
    void jobHasNoNetwork() throws Exception {
        Job job = run("var s = new java.net.Socket(); s.connect(new java.net.InetSocketAddress(\"1.1.1.1\", 443), 3000);"
                + " System.out.println(\"connected\");", 20);
        assertThat(job.status()).isEqualTo(JobStatus.RUNTIME_ERROR);
        assertThat(job.output()).doesNotContain("connected");
    }

    @Test
    void hugeOutputIsCutOff() throws Exception {
        Job job = run("String s = \"x\".repeat(1 << 20); for (int i = 0; i < 40; i++) System.out.print(s);", 20);
        assertThat(job.status()).isEqualTo(JobStatus.OUTPUT_LIMIT);
        assertThat(job.output().length()).isLessThanOrEqualTo(64 * 1024);
        assertThat(job.error()).isEqualTo("Output limit of 65536 bytes exceeded");
    }

    @Test
    void memoryBombFailsOnlyItsOwnJob() throws Exception {
        Job bomb = run("var l = new java.util.ArrayList<long[]>(); while (true) l.add(new long[1 << 20]);", 20);
        assertThat(bomb.status()).isEqualTo(JobStatus.OUT_OF_MEMORY);
        assertThat(bomb.error()).containsAnyOf("OutOfMemoryError", "Memory limit");
        assertThat(run("System.out.print(\"ok\");", 20).output()).isEqualTo("ok");
    }

    @Test
    void forkBombIsCapped() throws Exception {
        Job job = run("for (int i = 0; i < 3000; i++) new ProcessBuilder(\"sleep\", \"60\").start(); System.out.print(\"started all\");", 20);
        assertThat(job.status()).isEqualTo(JobStatus.RUNTIME_ERROR);
        assertThat(SandboxContainers.existing()).isEmpty();
    }

    /** Before isolation this ended the whole test process. */
    @Test
    void exitEndsOnlyTheJob() throws Exception {
        assertThat(run("System.out.print(\"bye\"); System.out.flush(); System.exit(3);", 20).error()).contains("exit code 3");
        assertThat(run("System.out.print(\"still here\");", 20).output()).isEqualTo("still here");
    }
}
