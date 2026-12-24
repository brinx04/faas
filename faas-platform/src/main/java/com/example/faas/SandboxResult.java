package com.example.faas;

/**
 * @param output what the program wrote to stdout
 * @param error what it wrote to stderr, headed by the reason if the job did not complete; null if empty
 */
public record SandboxResult(JobStatus status, String output, String error) {
}
