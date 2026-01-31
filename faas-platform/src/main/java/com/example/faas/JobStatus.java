package com.example.faas;

public enum JobStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED_COMPILATION,
    FAILED_RUNTIME,
    TIMEOUT
}