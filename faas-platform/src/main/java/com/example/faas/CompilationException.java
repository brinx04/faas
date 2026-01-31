package com.example.faas;

public class CompilationException extends RuntimeException {
    public CompilationException(String message) {
        super(message);
    }
}