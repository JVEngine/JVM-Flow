package io.jflow;

import io.jflow.diag.JFlowException;

import static org.junit.jupiter.api.Assertions.assertThrows;

final class TestSupport {

    private TestSupport() {
    }

    static String run(String source) {
        return JFlow.offline().runToString(source, "").replace("\r\n", "\n");
    }

    static String run(String source, String input) {
        return JFlow.offline().runToString(source, input).replace("\r\n", "\n");
    }

    static JFlowException fails(String source) {
        return assertThrows(JFlowException.class, () -> run(source));
    }

    static String codes(JFlowException e) {
        return String.join(",", e.diagnostics().stream().map(d -> d.code()).toList());
    }
}
