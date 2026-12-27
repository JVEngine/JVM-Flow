package io.jflow.interop;

import io.jflow.JFlow;
import io.jflow.diag.JFlowException;
import io.jflow.intent.LockFile;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class InteropTest {

    private static String run(String src) {
        return JFlow.offline(true).runToString(src, "").replace("\r\n", "\n");
    }

    @Test
    void hostInteropIsDisabledUnlessExplicitlyEnabled() {
        JFlowException failure = assertThrows(JFlowException.class,
                () -> JFlow.offline().runToString("""
                        use java "java.lang.Math"
                        say Math.abs(-1)
                        """, ""));
        assertEquals("V008", failure.diagnostics().get(0).code());
        assertEquals("1\n", run("""
                use java "java.lang.Math"
                say Math.abs(-1)
                """));
    }

    @Test
    void goBridgeRejectsUnpinnedExternalModules() {
        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> new GoBridge(null).load("github.com/example/module"));
        assertTrue(failure.getMessage().contains("not pinned"));
    }

    @Test
    void javaReflectionThroughLanguageValuesRequiresHostPermission() {
        JFlowException failure = assertThrows(JFlowException.class,
                () -> JFlow.offline().runToString("say \"text\".getClass()\n", ""));
        assertTrue(failure.diagnostics().get(0).message().contains("host interop is disabled"));
        assertEquals("TEXT\n", run("say \"text\".toUpperCase()\n"));
    }

    @Test
    void javaStaticsConstructorsAndMethods() {
        assertEquals("11 3\n[\"b\", \"a\"] 2 true\n2024-02-29 THURSDAY\nHELLO\n", run("""
                use java "java.lang.Math"
                use java "java.util.ArrayList"
                use java class "java.time.LocalDate" as Date
                say Math.max(3, 11), Math.abs(-3)
                let xs be new ArrayList()
                xs.add("b")
                xs.add("a")
                say xs, xs.size(), xs.contains("a")
                let d be Date.of(2024, 2, 28).plusDays(1)
                say d, d.getDayOfWeek()
                say "hello".toUpperCase()
                """));
    }

    @Test
    void javaOverloadsAreChosenDeterministically() {
        // Math.abs has int/long/float/double overloads; a whole number must pick a whole-number one.
        assertEquals("5 2.5\n", run("""
                use java "java.lang.Math"
                say Math.abs(-5), Math.abs(-2.5)
                """));
    }

    @Test
    void javaErrorsBecomeCatchableFailures() {
        assertEquals("caught\n", run("""
                use java "java.lang.Integer"
                attempt
                  say Integer.parseInt("not a number")
                on failure
                  say "caught"
                end
                """));
    }

    @Test
    void jvmHostCallsNamedIntentWithContractsAndJavaInterop() {
        JFlow jflow = JFlow.offline(true);
        var program = jflow.compile("""
                use java "java.lang.Math"
                let floor be 5
                define ordinary
                  return 10
                end
                intent bounded with n: "return n or the floor, whichever is bigger"
                  require n is at least 0
                  ensure result is at least floor and result is at most 20
                  return Math.max(floor, n)
                end
                """, "host.jflow", LockFile.empty(null), false, false).program();
        var in = InputStream.nullInputStream();
        assertEquals(5L, jflow.callIntent(program, "bounded", List.of(3), System.out, in));
        assertEquals(12L, jflow.callIntent(program, "bounded", List.of(12), System.out, in));
        var failure = assertThrows(JFlowException.class,
                () -> jflow.callIntent(program, "bounded", List.of(-1), System.out, in));
        assertEquals("R001", failure.diagnostics().get(0).code());
        assertTrue(failure.diagnostics().get(0).message().contains("n is at least 0"));
        var postcondition = assertThrows(JFlowException.class,
                () -> jflow.callIntent(program, "bounded", List.of(21), System.out, in));
        assertTrue(postcondition.diagnostics().get(0).message().contains("promised"));
        assertThrows(JFlowException.class, () -> jflow.callIntent(program, "bounded", List.of(), System.out, in));
        assertThrows(JFlowException.class, () -> jflow.callIntent(program, "ordinary", List.of(), System.out, in));
    }

    @Test
    void goPackagesAreCallable() throws Exception {
        assumeTrue(goAvailable(), "go toolchain not installed");
        assertEquals("GO! 4\n[\"a\", \"b\"]\n", run("""
                use go "strings"
                use go package "math" as m
                say strings.ToUpper("go!"), m.Sqrt(16)
                say strings.Split("a,b", ",")
                """));
    }

    private static boolean goAvailable() {
        try {
            Process p = new ProcessBuilder(System.getenv().getOrDefault("JFLOW_GO", "go"), "version")
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
