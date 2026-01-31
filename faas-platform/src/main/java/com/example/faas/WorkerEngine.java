package com.example.faas;

import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Component
public class WorkerEngine {

    private static final int WORKER_COUNT = 4;
    private static final long TIMEOUT_SECONDS = 5;

    private final JobService jobService;
    private final ExecutorService workerPool =
            Executors.newFixedThreadPool(WORKER_COUNT);

    public WorkerEngine(JobService jobService) {
        this.jobService = jobService;
    }

    @PostConstruct
    public void startWorkers() {
        System.out.println("Starting " + WORKER_COUNT + " workers...");

        for (int i = 1; i <= WORKER_COUNT; i++) {
            int workerId = i;
            workerPool.submit(() -> workerLoop(workerId));
        }
    }

    private void workerLoop(int workerId) {
        System.out.println("Worker-" + workerId + " started");

        while (true) {
            Job job = null;
            try {
                job = jobService.takeJob();
                job.setStatus(JobStatus.RUNNING);
                jobService.updateJob(job);

                System.out.println("Worker-" + workerId +
                        " executing job " + job.getJobId());

                String output = executeInDocker(job.getCode());

                job.setStatus(JobStatus.COMPLETED);
                job.setResult(output);

            } catch (CompilationException e) {
                if (job != null) {
                    job.setStatus(JobStatus.FAILED_COMPILATION);
                    job.setResult(e.getMessage());
                }

            } catch (ExecutionTimeoutException e) {
                if (job != null) {
                    job.setStatus(JobStatus.TIMEOUT);
                    job.setResult(e.getMessage());
                }

            } catch (Exception e) {
                if (job != null) {
                    job.setStatus(JobStatus.FAILED_RUNTIME);
                    job.setResult(e.getMessage());
                }

            } finally {
                if (job != null) {
                    jobService.updateJob(job);
                }
            }
        }
    }


    private String executeInDocker(String code) throws Exception {

        Path tempDir = Files.createTempDirectory("faas-job-");
        File javaFile = new File(tempDir.toFile(), "Main.java");

        try (FileWriter writer = new FileWriter(javaFile)) {
            writer.write(code);
        }

        ProcessBuilder pb = new ProcessBuilder(
                "docker", "run", "--rm",

                //Security hardening
                "--network", "none",
                "--read-only",
                "--tmpfs", "/tmp",// to allow tmp usage
                "--security-opt", "no-new-privileges",// prevent sudo attacks

                //Resource limits
                "--cpus=0.5",
                "--memory=256m",

                //Code mount
                "-v", tempDir.toAbsolutePath() + ":/app",
                "-w", "/app",

                "eclipse-temurin:17-alpine",
                "sh", "-c",
                "javac Main.java && java Main"
        );

        Process process = pb.start();

        boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        if (!finished) {
            process.destroyForcibly();
            throw new ExecutionTimeoutException(
                    "Execution exceeded " + TIMEOUT_SECONDS + " seconds");
        }

        String stdout = readStream(process.getInputStream());
        String stderr = readStream(process.getErrorStream());

        if (!stderr.isEmpty()) {
            if (stderr.contains("error:")) {
                throw new CompilationException(stderr);
            }
            throw new RuntimeException(stderr);
        }

        return stdout.isEmpty()
                ? "Execution finished with no output."
                : stdout;
    }

    private String readStream(InputStream stream) throws IOException {
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(stream));
        StringBuilder sb = new StringBuilder();
        String line;

        while ((line = reader.readLine()) != null) {
            sb.append(line).append("\n");
        }
        return sb.toString();
    }
}
