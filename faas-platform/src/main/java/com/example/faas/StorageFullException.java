package com.example.faas;

public class StorageFullException extends RuntimeException {
    public StorageFullException() {
        super("Storage is nearly full, so no new work is accepted. Try again later.");
    }
}
