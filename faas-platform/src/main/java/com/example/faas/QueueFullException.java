package com.example.faas;

/** The job was not accepted and nothing about it was kept. */
public class QueueFullException extends RuntimeException {
    public QueueFullException() {
        super("Too many jobs are waiting. Try again shortly.");
    }
}
