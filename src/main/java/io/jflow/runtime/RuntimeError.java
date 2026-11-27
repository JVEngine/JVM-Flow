package io.jflow.runtime;

/**
 * A failure while running a program. The interpreter attaches the source line
 * of the sentence that failed. JFlow code can intercept these with
 * {@code attempt ... on failure as e ... end}.
 */
public class RuntimeError extends RuntimeException {

    private int line;

    public RuntimeError(String message) {
        super(message);
    }

    public RuntimeError(String message, Throwable cause) {
        super(message, cause);
    }

    public int line() {
        return line;
    }

    public RuntimeError atLine(int newLine) {
        if (this.line == 0) {
            this.line = newLine;
        }
        return this;
    }
}
