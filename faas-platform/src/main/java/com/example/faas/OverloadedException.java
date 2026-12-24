package com.example.faas;

/** The request was fine, but there is no room for it now. */
public class OverloadedException extends RuntimeException {
    public OverloadedException(String message) {
        super(message);
    }
}
