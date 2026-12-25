package com.example.faas;

/** The sandbox itself failed, so nothing is known about the user's code. */
public class SandboxException extends RuntimeException {
    public SandboxException(String message, Throwable cause) {
        super(message, cause);
    }

    /** The container never reported that it started, so it was not given any code. */
    public static class NotStartedException extends SandboxException {
        private final String step;

        NotStartedException(String step, String reason) {
            super("Container failed at docker " + step + ": " + reason, null);
            this.step = step;
        }

        /** The docker command that failed or hung: create or start. */
        public String step() {
            return step;
        }
    }
}
