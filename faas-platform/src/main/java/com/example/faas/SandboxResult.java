package com.example.faas;

/**
 * @param output what the program wrote to stdout
 * @param error what it wrote to stderr, headed by the reason if the job did not complete; null if empty
 */
public record SandboxResult(JobStatus status, String output, String error, Timings timings) {

    /**
     * Milliseconds spent in each stage, measured by the worker. A stage that was not reached is null.
     *
     * @param create asking Docker for the container
     * @param start starting it, until the JVM inside is ready
     * @param compile sending the source and compiling it
     * @param run the program itself, until its container has ended
     */
    public record Timings(Long create, Long start, Long compile, Long run) {
        static final Timings NONE = new Timings(null, null, null, null);
    }
}
