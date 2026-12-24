package com.example.faas;

public class FunctionNotReadyException extends RuntimeException {
    public FunctionNotReadyException(String name) {
        super("There is no such version of " + name + " that is ready to call");
    }
}
