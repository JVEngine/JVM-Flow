package io.jflow.diag;

import java.util.List;
import java.util.stream.Collectors;

/** Raised for any parse, verification, intent-resolution or runtime failure. */
public class JFlowException extends RuntimeException {

    private final transient List<Diagnostic> diagnostics;

    public JFlowException(List<Diagnostic> diagnostics) {
        super(diagnostics.stream().map(Diagnostic::toString).collect(Collectors.joining("\n")));
        this.diagnostics = List.copyOf(diagnostics);
    }

    public JFlowException(String code, int line, String message) {
        this(code, line, 0, message, null);
    }

    public JFlowException(String code, int line, int column, String message, String hint) {
        this(List.of(new Diagnostic(code, line, column, message, hint)));
    }

    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    public String format(String fileName) {
        return diagnostics.stream().map(d -> d.format(fileName)).collect(Collectors.joining("\n"));
    }
}
