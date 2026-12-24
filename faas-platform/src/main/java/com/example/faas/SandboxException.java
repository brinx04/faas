package com.example.faas;

/** The sandbox itself failed, so nothing is known about the user's code. */
public class SandboxException extends RuntimeException {
    public SandboxException(String message, Throwable cause) {
        super(message, cause);
    }
}
