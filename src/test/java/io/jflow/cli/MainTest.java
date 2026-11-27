package io.jflow.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int jflow(String... args) {
        return Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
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
    void examplesRun() {
        for (String example : new String[] {"hello", "basics", "intents", "java_interop"}) {
            assertEquals(0, jflow("run", "examples/" + example + ".jflow"), () -> err.toString(StandardCharsets.UTF_8));
        }
    }
}
