package io.jflow.intent;

import com.sun.net.httpserver.HttpServer;
import io.jflow.JFlow;
import io.jflow.diag.JFlowException;
import io.jflow.interop.Bridges;
import io.jflow.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntentEngineTest {

    private static String run(JFlow jflow, IntentEngine.Result result) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        jflow.run(result.program(), new PrintStream(buffer, true, StandardCharsets.UTF_8),
                new ByteArrayInputStream(new byte[0]));
        return buffer.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void rulesResolveCommonGoalsDeterministically() {
        String out = JFlow.offline().runToString("""
                intent factorial with n: "Compute the factorial of n."
                  ensure result is at least 1
                end
                intent fib with n: "the nth fibonacci number" end
                intent add with a and b: "add a and b" end
                intent biggest with xs: "find the largest of the numbers" end
                intent check with n: "check if n is even" end
                intent prime with n: "is n prime" end
                intent ordered with xs: "sort xs in descending order" end
                let total be 42
                intent "say the total" end
                intent "greet Grace Hopper" end
                say factorial(6), fib(10), add(2, 3), biggest([4, 8, 1]), check(3), prime(97), ordered([2, 9, 4])
                """, "").replace("\r\n", "\n");
        assertEquals("42\nHello, Grace Hopper!\n720 55 5 8 false true [9, 4, 2]\n", out);
    }

    @Test
    void contractsAreEnforcedAtRunTime() {
        JFlowException e = assertThrows(JFlowException.class, () -> JFlow.offline().runToString("""
                intent half with n: "compute the half of n"
                  require n is even otherwise "n must be even, got {n}"
                end
                say half(3)
                """, ""));
        assertEquals("n must be even, got 3", e.diagnostics().get(0).message());
        assertEquals(2, e.diagnostics().get(0).line());
    }

    @Test
    void unresolvedIntentIsACompileError() {
        JFlowException e = assertThrows(JFlowException.class,
                () -> JFlow.offline().runToString("intent \"compose a sonnet about rain\" end", ""));
        assertEquals("I005", e.diagnostics().get(0).code());
    }

    @Test
    void handWrittenBodyWins() {
        assertEquals("custom\n", JFlow.offline().runToString("""
                intent "greet the world"
                  say "custom"
                end
                """, "").replace("\r\n", "\n"));
    }

    @Test
    void lockFileIsUsedAndPinsTheImplementation(@TempDir Path dir) {
        String src = "intent \"compose a haiku\" end\n";
        LockFile lock = LockFile.empty(dir.resolve("p.jflow.lock"));
        IntentResolver poet = fixed("say \"an old silent pond\"");
        JFlow withAi = new JFlow(new Bridges(), List.of(new RuleBasedResolver(), poet));
        IntentEngine.Result resolved = withAi.compile(src, "p.jflow", lock, true, false);
        assertTrue(resolved.lockChanged());
        lock.save();

        // A plain build has no AI at all; it must use the locked code.
        LockFile reloaded = LockFile.load(dir.resolve("p.jflow.lock"));
        assertEquals(1, reloaded.size());
        IntentEngine.Result built = JFlow.offline().compile(src, "p.jflow", reloaded, false, false);
        assertEquals(IntentEngine.Status.LOCKED, built.reports().get(0).status());
        assertEquals("an old silent pond\n", run(JFlow.offline(), built));

        // Changing the goal changes the key, so the old entry is no longer used.
        assertThrows(JFlowException.class,
                () -> JFlow.offline().compile("intent \"compose a limerick\" end\n", "p.jflow", reloaded, false, false));
    }

    @Test
    void generativeResolversAreNeverUsedOutsideResolve() {
        AtomicInteger calls = new AtomicInteger();
        IntentResolver ai = new IntentResolver() {
            public String name() {
                return "ai:test";
            }

            public boolean deterministic() {
                return false;
            }

            public java.util.Optional<String> propose(ResolutionRequest r) {
                calls.incrementAndGet();
                return java.util.Optional.of("say 1");
            }
        };
        JFlow jflow = new JFlow(new Bridges(), List.of(ai));
        assertThrows(JFlowException.class,
                () -> jflow.compile("intent \"do magic\" end", "x", LockFile.empty(null), false, false));
        assertEquals(0, calls.get());
    }

    @Test
    void forbiddenAndInvalidProposalsAreRejected() {
        JFlow jflow = new JFlow(new Bridges(), List.of(fixed("use java \"java.lang.System\"\nsay 1")));
        JFlowException e = assertThrows(JFlowException.class,
                () -> jflow.compile("intent \"do magic\" end", "x", LockFile.empty(null), true, false));
        assertTrue(e.diagnostics().get(0).message().contains("may not contain"));
    }

    @Test
    void aiRepairLoopFeedsDiagnosticsBack() throws Exception {
        List<String> prompts = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            @SuppressWarnings("unchecked")
            Map<String, Object> req = (Map<String, Object>) Json.parse(body);
            List<?> messages = (List<?>) req.get("messages");
            String user = (String) ((Map<?, ?>) messages.get(1)).get("content");
            prompts.add(user);
            String code = prompts.size() == 1
                    ? "say totl"                       // wrong name -> verifier rejects it
                    : "say \"Total is {total}\"";       // repaired
            String answer = Json.write(Map.of("choices", List.of(Map.of("message",
                    Map.of("role", "assistant", "content", "Here you go:\n```jflow\n" + code + "\n```")))));
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            LlmResolver ai = LlmResolver.fromEnvironment(Map.of("JFLOW_AI_URL", url, "JFLOW_AI_MODEL", "test")).orElseThrow();
            JFlow jflow = new JFlow(new Bridges(), List.of(new RuleBasedResolver(), ai));
            LockFile lock = LockFile.empty(null);
            IntentEngine.Result r = jflow.compile("""
                    let total be 7
                    intent "announce the running total to the user" end
                    """, "x.jflow", lock, true, false);
            assertEquals(2, prompts.size());
            assertTrue(prompts.get(1).contains("V004"), prompts.get(1));
            assertTrue(prompts.get(1).contains("Did you mean 'total'?"));
            assertEquals("ai:test", r.reports().get(0).resolver());
            assertEquals("Total is 7\n", run(jflow, r));
            assertEquals(1, lock.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void keyIsStableAndIgnoresCaseAndSpacing() {
        var a = io.jflow.parser.Parser.parse("intent f with x: \"Double  the value.\" end", "a");
        var b = io.jflow.parser.Parser.parse("intent f with x: \"double the value\" end", "b");
        var c = io.jflow.parser.Parser.parse("intent f with y: \"double the value\" end", "c");
        String ka = IntentEngine.key((io.jflow.ast.Stmt.Intent) a.statements().get(0));
        assertEquals(ka, IntentEngine.key((io.jflow.ast.Stmt.Intent) b.statements().get(0)));
        assertFalse(ka.equals(IntentEngine.key((io.jflow.ast.Stmt.Intent) c.statements().get(0))));
    }

    private static IntentResolver fixed(String code) {
        return new IntentResolver() {
            public String name() {
                return "fixed";
            }

            public boolean deterministic() {
                return false;
            }

            public java.util.Optional<String> propose(ResolutionRequest r) {
                return java.util.Optional.of(code);
            }
        };
    }
}
