package com.example.faas;

public class IdempotencyMismatchException extends RuntimeException {
    public IdempotencyMismatchException() {
        super("This Idempotency-Key was already used for a different request");
    }
}
