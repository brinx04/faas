package com.example.faas;

/**
 * @param output what the program wrote to stdout
 * @param error what it wrote to stderr, headed by the reason if the job did not complete; null if empty
 * @param exitCode the program's own exit code, or null if it was stopped or never ran
 */
public record SandboxResult(JobStatus status, String output, String error, Integer exitCode, Timings timings) {

    /**
     * Milliseconds spent in each stage, measured by the worker. A stage that was not reached is null.
     *
     * @param create asking Docker for the container
     * @param start starting it, until the JVM inside is ready
     * @param compile sending the source and compiling it
     * @param run the program itself, until its container has ended
     */
    public record Timings(Long create, Long start, Long compile, Long run) {
    }
}
