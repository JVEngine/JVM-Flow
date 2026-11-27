package io.jflow.interop;

import io.jflow.JFlow;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class InteropTest {

    private static String run(String src) {
        return JFlow.offline().runToString(src, "");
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
