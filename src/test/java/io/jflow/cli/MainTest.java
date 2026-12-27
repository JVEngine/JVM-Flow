package io.jflow.cli;

import io.jflow.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int jflow(String... args) {
        return jflowWithInput("", args);
    }

    private int jflowWithInput(String input, String... args) {
        out.reset();
        err.reset();
        return Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
    }

    private Map<?, ?> jsonOutput() {
        assertEquals(0, err.size());
        return (Map<?, ?>) Json.parse(out.toString(StandardCharsets.UTF_8));
    }

    private Map<?, ?> firstObject(Map<?, ?> json, String field) {
        return (Map<?, ?>) ((List<?>) json.get(field)).get(0);
    }

    @Test
    void runCheckResolveExplain(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("app.jflow");
        Files.writeString(file, "intent twice with n: \"compute the double of n\" end\nsay twice(21)\n");
        assertEquals(0, jflow("run", file.toString()));
        assertEquals("42\n", out.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
        assertEquals(0, jflow("check", file.toString()));
        assertEquals(0, jflow("resolve", file.toString()));
        assertTrue(Files.exists(dir.resolve("app.jflow.lock")));
        assertEquals(0, jflow("explain", file.toString()));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("return n times 2"));
    }

    @Test
    void resolveSavesLockEvenWhenSomeIntentsAreUnresolved(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("partial.jflow");
        Files.writeString(file, "intent twice with n: \"compute the double of n\" end\n"
                + "intent ponder with n: \"contemplate the meaning of n\" end\n"
                + "say twice(21)\n");
        assertEquals(1, jflow("resolve", file.toString()));
        assertTrue(Files.readString(dir.resolve("partial.jflow.lock")).contains("n times 2"));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("I005"));
    }

    @Test
    void errorsAndUsage(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("bad.jflow");
        Files.writeString(file, "say nope\n");
        assertEquals(1, jflow("run", file.toString()));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("error[V004]"));
        assertEquals(2, jflow());
        assertEquals(2, jflow("frobnicate", "x.jflow"));
        assertEquals(0, jflow("version"));
    }

    @Test
    void jsonInspectionAndCandidateRepairDoNotWriteFiles(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("app.jflow");
        Path body = dir.resolve("candidate.jflow");
        Path lock = dir.resolve("app.jflow.lock");
        String program = "intent twice with n: \"compute the double of n\" end\n";
        Files.writeString(source, program);
        assertEquals(0, jflow("resolve", source.toString()));
        String pinned = Files.readString(lock);

        assertEquals(0, jflow("explain", source.toString(), "--json"));
        Map<?, ?> intent = firstObject(jsonOutput(), "intents");
        assertEquals("locked", intent.get("status"));
        assertEquals("return n times 2", intent.get("source"));

        Files.writeString(body, "return unknown\n");
        assertEquals(1, jflow("check-candidate", source.toString(), "twice", body.toString(), "--json"));
        Map<?, ?> rejected = jsonOutput();
        assertEquals(false, rejected.get("ok"));
        assertEquals("V004", firstObject(rejected, "diagnostics").get("code"));

        assertEquals(1, jflowWithInput("if true\nuse java \"java.lang.Math\"\nend\nreturn n\n",
                "check-candidate", source.toString(), "twice", "-", "--json"));
        assertEquals("I002", firstObject(jsonOutput(), "diagnostics").get("code"));

        assertEquals(0, jflowWithInput("return n plus n\n",
                "check-candidate", source.toString(), "twice", "-", "--json"));
        Map<?, ?> accepted = jsonOutput();
        assertEquals(true, accepted.get("ok"));
        assertEquals("candidate", firstObject(accepted, "intents").get("resolver"));
        assertEquals(program, Files.readString(source));
        assertEquals(pinned, Files.readString(lock));
    }

    @Test
    void jsonDistinguishesUnresolvedInspectionFromFailedVerification(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("app.jflow");
        Files.writeString(source, "intent mystery: \"ponder the nature of reality\" end\n");
        assertEquals(0, jflow("explain", source.toString(), "--json"));
        assertEquals("unresolved", firstObject(jsonOutput(), "intents").get("status"));
        assertEquals(1, jflow("check", source.toString(), "--json"));
        assertEquals("I005", firstObject(jsonOutput(), "diagnostics").get("code"));
        assertEquals(1, jflowWithInput("return 42",
                "check-candidate", source.toString(), "missing", "-", "--json"));
        assertEquals("I006", firstObject(jsonOutput(), "diagnostics").get("code"));
        assertFalse(Files.exists(dir.resolve("app.jflow.lock")));
    }

    @Test
    void examplesRun() {
        for (String example : new String[] {"hello", "basics", "intents", "java_interop"}) {
            int status = example.equals("java_interop")
                    ? jflow("run", "examples/" + example + ".jflow", "--allow-host-interop")
                    : jflow("run", "examples/" + example + ".jflow");
            assertEquals(0, status, () -> err.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void hostInteropMustBeEnabledExplicitly(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("interop.jflow");
        Files.writeString(source, "use java \"java.lang.Math\"\nsay Math.abs(-3)\n");
        assertEquals(1, jflow("run", source.toString()));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("V008"));
        assertEquals(0, jflow("run", source.toString(), "--allow-host-interop"));
        assertEquals("3\n", out.toString(StandardCharsets.UTF_8));
    }
}
