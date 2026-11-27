package io.jflow;

import io.jflow.diag.JFlowException;
import org.junit.jupiter.api.Test;

import static io.jflow.TestSupport.codes;
import static io.jflow.TestSupport.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosticsTest {

    @Test
    void unknownNameSuggestsCloseMatch() {
        JFlowException e = fails("let count be 1\nsay cuont");
        assertEquals("V004", codes(e));
        assertEquals(2, e.diagnostics().get(0).line());
        assertEquals("Did you mean 'count'?", e.diagnostics().get(0).hint());
    }

    @Test
    void structuralRules() {
        JFlowException e = fails("""
                stop
                return 1
                define f with a
                  return a
                end
                define f with b
                  return b
                end
                say f(1, 2)
                3 plus 4
                use cobol "X"
                ensure true
                """);
        assertEquals("V002,V001,V003,V009,V007,V008,V006", codes(e));
    }

    @Test
    void intentsMustBeTopLevel() {
        assertEquals("V005", codes(fails("""
                if true
                  intent "say hi" end
                end
                """)));
    }

    @Test
    void parseErrorsExplainWhatToWrite() {
        JFlowException e = fails("greet Bob please");
        assertTrue(e.diagnostics().get(0).code().startsWith("P"));
        assertTrue(e.diagnostics().get(0).hint().contains("intent"));
        assertTrue(fails("if true\n  say 1\n").format("x.jflow").contains("never closed"));
    }

    @Test
    void runtimeErrorsCarryLine() {
        JFlowException e = fails("let xs be [1]\nsay item 5 of xs");
        assertEquals("R001", codes(e));
        assertEquals(2, e.diagnostics().get(0).line());
        assertTrue(e.diagnostics().get(0).message().contains("positions start at 1"));
    }

    @Test
    void conditionsMustBeTrueOrFalse() {
        assertTrue(fails("if 1 then say 2").diagnostics().get(0).message().contains("true/false"));
    }

    @Test
    void integerOverflowIsAnErrorNotAWrapAround() {
        assertEquals("R001", codes(fails("say 9223372036854775807 plus 1")));
    }
}
