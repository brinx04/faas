package com.example.faas;

public enum JobStatus {
    QUEUED,
    RUNNING,
    /** The program ended with exit code 0. */
    COMPLETED,
    COMPILE_ERROR,
    /** The program ended with another exit code, which includes an uncaught exception. */
    RUNTIME_ERROR,
    TIMEOUT,
    OUT_OF_MEMORY,
    OUTPUT_LIMIT,
    CANCELLED,
    /** Every allowed attempt was lost to a worker or Docker failure. Nothing is known about the code. */
    ABANDONED;

    public boolean finished() {
        return this != QUEUED && this != RUNNING;
    }
}
