package io.jflow.diag;

/**
 * A structured compiler/runtime message. Diagnostics are designed to be read by
 * humans <em>and</em> fed back to an AI provider during the intent repair loop.
 *
 * @param code    stable rule identifier, e.g. {@code V004}
 * @param line    1-based source line (0 when unknown)
 * @param column  1-based source column (0 when unknown)
 * @param message what went wrong
 * @param hint    optional suggestion on how to fix it (may be {@code null})
 */
public record Diagnostic(String code, int line, int column, String message, String hint) {

    public String format(String fileName) {
        StringBuilder sb = new StringBuilder();
        sb.append(fileName == null ? "<input>" : fileName);
        if (line > 0) {
            sb.append(':').append(line);
            if (column > 0) {
                sb.append(':').append(column);
            }
        }
        sb.append(": error[").append(code).append("]: ").append(message);
        if (hint != null && !hint.isBlank()) {
            sb.append("\n  hint: ").append(hint);
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return format(null);
    }
}
