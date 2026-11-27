package io.jflow.cli;

import io.jflow.JFlow;
import io.jflow.ast.Stmt;
import io.jflow.diag.JFlowException;
import io.jflow.intent.IntentEngine;
import io.jflow.intent.LockFile;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code jflow} command line.
 *
 * <pre>
 *   jflow run     file.jflow            run (lock + deterministic rules, never AI)
 *   jflow check   file.jflow            parse, resolve and verify without running
 *   jflow resolve file.jflow [--refresh] complete intents (rules, then AI) and write file.jflow.lock
 *   jflow explain file.jflow            show every intent, how it is implemented and the code
 *   jflow version
 * </pre>
 * Exit codes: 0 success, 1 program/compile error, 2 wrong usage.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        List<String> rest = new ArrayList<>(List.of(args));
        boolean refresh = rest.remove("--refresh");
        if (rest.isEmpty() || rest.contains("-h") || rest.contains("--help") || rest.get(0).equals("help")) {
            usage(rest.isEmpty() ? err : out);
            return rest.isEmpty() ? 2 : 0;
        }
        String command = rest.get(0);
        if (command.equals("version") || command.equals("--version")) {
            out.println("jflow " + JFlow.VERSION);
            return 0;
        }
        if (command.endsWith(".jflow") && rest.size() == 1) {
            rest.add(0, "run");
            command = "run";
        }
        if (rest.size() != 2 || !List.of("run", "check", "resolve", "explain").contains(command)) {
            usage(err);
            return 2;
        }
        Path file = Path.of(rest.get(1));
        String source;
        try {
            source = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            err.println("jflow: cannot read " + file + ": " + e.getMessage());
            return 2;
        }
        String name = file.toString();
        JFlow jflow = JFlow.standard(System.getenv());
        try {
            Path lockPath = LockFile.pathFor(file);
            LockFile lock = LockFile.load(lockPath);
            boolean generative = command.equals("resolve");
            IntentEngine.Result result = command.equals("explain") || generative
                    ? jflow.complete(source, name, lock, generative, refresh)
                    : jflow.compile(source, name, lock, false, refresh);
            switch (command) {
                case "run" -> jflow.run(result.program(), out, System.in);
                case "check" -> out.println(name + ": ok (" + result.reports().size() + " intent(s))");
                case "resolve" -> {
                    if (result.lockChanged()) {
                        lock.save();
                    }
                    for (IntentEngine.Report r : result.reports()) {
                        out.println(describe(r));
                    }
                    out.println(result.lockChanged() ? "wrote " + lockPath : "lock file is up to date");
                    // Save what could be resolved first; then report anything still wrong.
                    jflow.verify(result, name);
                }
                case "explain" -> explain(result, out);
                default -> throw new IllegalStateException(command);
            }
            return 0;
        } catch (JFlowException e) {
            out.flush();
            err.println(e.format(name));
            return 1;
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            err.println("jflow: " + e.getMessage());
            return 1;
        }
    }

    private static String describe(IntentEngine.Report r) {
        String how = switch (r.status()) {
            case WRITTEN -> "written by hand";
            case LOCKED -> "from lock (" + r.resolver() + ")";
            case RESOLVED -> "resolved by " + r.resolver();
            case UNRESOLVED -> "UNRESOLVED";
        };
        return "intent " + r.intent().displayName() + " [line " + r.intent().line() + "]: " + how;
    }

    private static void explain(IntentEngine.Result result, PrintStream out) {
        if (result.reports().isEmpty()) {
            out.println("This program declares no intents.");
        }
        for (IntentEngine.Report r : result.reports()) {
            Stmt.Intent i = r.intent();
            out.println(describe(r));
            out.println("  goal:   " + i.goal());
            if (!i.params().isEmpty()) {
                out.println("  inputs: " + String.join(", ", i.params()));
            }
            i.requires().forEach(c -> out.println("  requires: " + c.text()));
            i.ensures().forEach(c -> out.println("  ensures:  " + c.text()));
            out.println("  key:    " + r.key());
            if (r.source() != null) {
                out.println("  code:");
                r.source().lines().forEach(l -> out.println("    " + l));
            }
        }
    }

    private static void usage(PrintStream s) {
        s.println("""
                JFlow %s - an intent-based programming language

                usage:
                  jflow run     <file.jflow>              run a program (uses the lock file, never calls AI)
                  jflow check   <file.jflow>              check a program without running it
                  jflow resolve <file.jflow> [--refresh]  complete intents with rules/AI and write <file>.lock
                  jflow explain <file.jflow>              show each intent and the code that implements it
                  jflow version

                AI (optional, only for 'resolve'):
                  JFLOW_AI_URL    OpenAI-compatible base URL, e.g. https://api.openai.com/v1
                  JFLOW_AI_KEY    API key
                  JFLOW_AI_MODEL  model name (default gpt-4o-mini)""".formatted(JFlow.VERSION));
    }
}
