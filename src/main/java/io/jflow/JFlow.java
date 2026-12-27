package io.jflow;

import io.jflow.ast.Program;
import io.jflow.ast.Stmt;
import io.jflow.diag.Diagnostic;
import io.jflow.diag.JFlowException;
import io.jflow.intent.IntentEngine;
import io.jflow.intent.IntentResolver;
import io.jflow.intent.LlmResolver;
import io.jflow.intent.LockFile;
import io.jflow.intent.RuleBasedResolver;
import io.jflow.interop.Bridges;
import io.jflow.parser.Parser;
import io.jflow.runtime.Interpreter;
import io.jflow.semantic.Verifier;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The JFlow pipeline in one place:
 * <pre>
 *   source ─► parse ─► resolve intents (lock ► rules ► AI) ─► verify ─► run
 * </pre>
 * Embedders and tools (CLI, tests, a future LSP or bytecode backend) should go
 * through this class.
 */
public final class JFlow {

    public static final String VERSION = "0.1.0";

    private final Bridges bridges;
    private final IntentEngine engine;

    public JFlow(Bridges bridges, List<IntentResolver> resolvers) {
        this.bridges = bridges;
        this.engine = new IntentEngine(bridges, resolvers);
    }

    /** Deterministic rules, plus an AI resolver when {@code JFLOW_AI_URL} is set. */
    public static JFlow standard(Map<String, String> env) {
        return standard(env, false);
    }

    /** Deterministic rules and optional AI resolution, with explicit host-interop permission. */
    public static JFlow standard(Map<String, String> env, boolean allowHostInterop) {
        List<IntentResolver> resolvers = new ArrayList<>();
        resolvers.add(new RuleBasedResolver());
        LlmResolver.fromEnvironment(env).ifPresent(resolvers::add);
        return new JFlow(new Bridges(allowHostInterop), resolvers);
    }

    /** Offline configuration: rules only. */
    public static JFlow offline() {
        return offline(false);
    }

    /** Offline configuration with explicit host-interop permission. */
    public static JFlow offline(boolean allowHostInterop) {
        return new JFlow(new Bridges(allowHostInterop), List.of(new RuleBasedResolver()));
    }

    public Bridges bridges() {
        return bridges;
    }

    /**
     * Parses, completes and verifies a program.
     *
     * @param generative allow AI resolvers and record accepted results in {@code lock}
     * @param refresh    ignore existing lock entries
     * @throws JFlowException with all diagnostics when the program is not valid
     */
    public IntentEngine.Result compile(String source, String fileName, LockFile lock, boolean generative,
                                       boolean refresh) {
        IntentEngine.Result result = complete(source, fileName, lock, generative, refresh);
        verify(result, fileName);
        return result;
    }

    /**
     * Verifies a completed program, reporting intents that are still unresolved.
     *
     * @throws JFlowException with all diagnostics when the program is not valid
     */
    public void verify(IntentEngine.Result result, String fileName) {
        List<Diagnostic> problems = new ArrayList<>(Verifier.verify(result.program(), bridges));
        for (IntentEngine.Report r : result.unresolved()) {
            String why = r.problems().isEmpty() ? ""
                    : " Last proposal was rejected: " + r.problems().get(0).message() + ".";
            problems.add(new Diagnostic("I005", r.intent().line(), 0,
                    "Intent " + r.intent().displayName() + " has no implementation yet." + why,
                    "Write the steps inside the intent, or run 'jflow resolve " + fileName
                            + "' with JFLOW_AI_URL set so AI can propose them."));
        }
        if (!problems.isEmpty()) {
            problems.sort((a, b) -> Integer.compare(a.line(), b.line()));
            throw new JFlowException(problems);
        }
    }

    /** Parses and completes intents without the final verification (used by {@code jflow explain}). */
    public IntentEngine.Result complete(String source, String fileName, LockFile lock, boolean generative,
                                        boolean refresh) {
        return engine.resolve(Parser.parse(source, fileName), lock, generative, refresh);
    }

    /** Verifies a proposed body for a named intent, without writing source or lock files. */
    public IntentEngine.Result checkCandidate(String source, String fileName, LockFile lock,
                                              String intentName, String body) {
        IntentEngine.Result result = engine.resolveWithCandidate(Parser.parse(source, fileName), lock, intentName, body);
        verify(result, fileName);
        return result;
    }

    public void run(Program program, PrintStream out, InputStream in) {
        new Interpreter(out, in, bridges).run(program);
    }

    /**
     * Initializes a verified program and calls a named intent with ordinary JVM values.
     * Each call uses a fresh interpreter and runs top-level statements before invoking the intent.
     */
    public Object callIntent(Program program, String name, List<?> args, PrintStream out, InputStream in) {
        return new Interpreter(out, in, bridges).runIntent(program, name, args);
    }

    /** Runs a verified example in a fresh interpreter, including top-level initialization. */
    public Interpreter.ExampleResult runExample(Program program, Stmt.Example example,
                                                 PrintStream out, InputStream in) {
        return new Interpreter(out, in, bridges).runExample(program, example);
    }

    /** Compiles (rules + lock only) and runs a source text, returning everything it printed. */
    public String runToString(String source, String input) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        IntentEngine.Result result = compile(source, "<test>", LockFile.empty(null), false, false);
        run(result.program(), out, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
        return buffer.toString(StandardCharsets.UTF_8);
    }
}
