package com.example.faas;

/** The request asks for something the service does not allow. The message is safe to show. */
public class InvalidJobException extends RuntimeException {
    public InvalidJobException(String message) {
        super(message);
    }
}
