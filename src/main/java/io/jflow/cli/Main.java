package io.jflow.cli;

import io.jflow.JFlow;
import io.jflow.ast.Stmt;
import io.jflow.diag.Diagnostic;
import io.jflow.diag.JFlowException;
import io.jflow.intent.IntentEngine;
import io.jflow.intent.LockFile;
import io.jflow.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code jflow} command line.
 *
 * <pre>
 *   jflow run     file.jflow            run (lock + deterministic rules, never AI)
 *   jflow check   file.jflow            parse, resolve and verify without running
 *   jflow check-candidate file.jflow intent body  verify a replacement without writing it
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
        return run(args, out, err, System.in);
    }

    static int run(String[] args, PrintStream out, PrintStream err, InputStream in) {
        List<String> rest = new ArrayList<>(List.of(args));
        boolean refresh = rest.remove("--refresh");
        boolean allowHostInterop = rest.remove("--allow-host-interop");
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
        boolean candidate = command.equals("check-candidate") || command.equals("test-candidate");
        boolean behavior = command.equals("test-examples") || command.equals("test-candidate");
        boolean json = List.of("check", "check-candidate", "explain", "test-examples", "test-candidate").contains(command)
                && rest.remove("--json");
        if (rest.size() != (candidate ? 4 : 2)
                || !List.of("run", "check", "check-candidate", "resolve", "explain",
                            "test-examples", "test-candidate").contains(command)
                || (candidate && refresh)) {
            usage(err);
            return 2;
        }
        String name = rest.get(1);
        try {
            Path file = Path.of(name);
            String source = readSource(file);
            name = file.toString();
            boolean generative = command.equals("resolve");
            JFlow jflow = generative ? JFlow.standard(System.getenv(), allowHostInterop)
                    : JFlow.offline(allowHostInterop);
            Path lockPath = LockFile.pathFor(file);
            LockFile lock = LockFile.load(lockPath);
            IntentEngine.Result result;
            if (candidate) {
                String body = rest.get(3).equals("-") ? new String(in.readAllBytes(), StandardCharsets.UTF_8)
                        : readSource(Path.of(rest.get(3)));
                result = jflow.checkCandidate(source, name, lock, rest.get(2), body);
            } else {
                result = command.equals("explain") || generative
                        ? jflow.complete(source, name, lock, generative, refresh)
                        : jflow.compile(source, name, lock, false, refresh);
            }
            if (json && !behavior) {
                printJson(out, name, result.reports(), List.of());
                return 0;
            }
            switch (command) {
                case "run" -> jflow.run(result.program(), out, in);
                case "check", "check-candidate" -> out.println(name + ": ok (" + result.reports().size() + " intent(s))");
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
                case "test-examples", "test-candidate" -> {
                    return testExamples(jflow, result, name, out, json);
                }
                default -> throw new IllegalStateException(command);
            }
            return 0;
        } catch (JFlowException e) {
            if (json) {
                printJson(out, name, List.of(), e.diagnostics());
            } else {
                out.flush();
                err.println(e.format(name));
            }
            return 1;
        } catch (IOException e) {
            return commandError(out, err, json, name, "C001", e.getMessage(), 2);
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            return commandError(out, err, json, name, "C002", e.getMessage(), 1);
        }
    }

    private static int testExamples(JFlow jflow, IntentEngine.Result program, String file, PrintStream out,
                                    boolean json) {
        List<Stmt.Example> examples = program.program().statements().stream()
                .filter(Stmt.Example.class::isInstance).map(Stmt.Example.class::cast).toList();
        if (examples.isEmpty()) {
            throw new JFlowException("E001", 0, 0, "No behavior examples were found",
                    "Add an example such as 'example twice(2) expect 4'.");
        }
        List<Map<String, Object>> results = new ArrayList<>();
        boolean ok = true;
        try (PrintStream ignored = new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8)) {
            for (Stmt.Example example : examples) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("intent", example.intent());
                entry.put("line", example.line());
                try {
                    var result = jflow.runExample(program.program(), example, ignored, InputStream.nullInputStream());
                    entry.put("passed", result.passed());
                    entry.put("expected", result.expected());
                    entry.put("actual", result.actual());
                    entry.put("diagnostics", List.of());
                    ok &= result.passed();
                } catch (JFlowException e) {
                    entry.put("passed", false);
                    entry.put("expected", null);
                    entry.put("actual", null);
                    entry.put("diagnostics", e.diagnostics().stream().map(Main::jsonDiagnostic).toList());
                    ok = false;
                }
                results.add(entry);
            }
        }
        if (json) {
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("version", 1);
            response.put("ok", ok);
            response.put("file", file);
            response.put("examples", results);
            response.put("diagnostics", List.of());
            out.writeBytes((Json.write(response) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } else {
            for (Map<String, Object> entry : results) {
                out.println(file + ":" + entry.get("line") + ": "
                        + (Boolean.TRUE.equals(entry.get("passed")) ? "PASS " : "FAIL ") + entry.get("intent")
                        + (entry.get("actual") != null
                        ? " expected " + entry.get("expected") + ", got " + entry.get("actual")
                        : " " + entry.get("diagnostics")));
            }
        }
        return ok ? 0 : 1;
    }

    private static String readSource(Path path) throws IOException {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IOException("cannot read " + path + ": " + e.getMessage(), e);
        }
    }

    private static int commandError(PrintStream out, PrintStream err, boolean json, String file,
                                    String code, String message, int exit) {
        if (json) {
            printJson(out, file, List.of(), List.of(new Diagnostic(code, 0, 0, message, null)));
        } else {
            err.println("jflow: " + message);
        }
        return exit;
    }

    private static void printJson(PrintStream out, String file, List<IntentEngine.Report> reports,
                                  List<Diagnostic> diagnostics) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("version", 1);
        response.put("ok", diagnostics.isEmpty());
        response.put("file", file);
        response.put("intents", reports.stream().map(Main::jsonIntent).toList());
        response.put("diagnostics", diagnostics.stream().map(Main::jsonDiagnostic).toList());
        out.writeBytes((Json.write(response) + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static Map<String, Object> jsonIntent(IntentEngine.Report report) {
        Stmt.Intent intent = report.intent();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("name", intent.name());
        value.put("line", intent.line());
        value.put("goal", intent.goal());
        value.put("inputs", intent.params());
        value.put("requires", intent.requires().stream().map(Stmt.Contract::text).toList());
        value.put("ensures", intent.ensures().stream().map(Stmt.Contract::text).toList());
        value.put("key", report.key());
        value.put("status", report.status().name().toLowerCase(java.util.Locale.ROOT));
        value.put("resolver", report.resolver());
        value.put("source", report.source());
        value.put("diagnostics", report.problems().stream().map(Main::jsonDiagnostic).toList());
        return value;
    }

    private static Map<String, Object> jsonDiagnostic(Diagnostic diagnostic) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("code", diagnostic.code());
        value.put("line", diagnostic.line());
        value.put("column", diagnostic.column());
        value.put("message", diagnostic.message());
        value.put("hint", diagnostic.hint());
        return value;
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
                  jflow run     <file.jflow> [--allow-host-interop]
                                                         run a program (uses the lock file, never calls AI)
                  jflow check   <file.jflow> [--json]     check a program without running it
                  jflow check-candidate <file.jflow> <intent> <body|-> [--json]
                                                         check a replacement body (file or stdin) without writing it
                  jflow test-examples <file.jflow> [--json]  execute declared behavior examples
                  jflow test-candidate <file.jflow> <intent> <body|-> [--json]
                                                         test a replacement without writing it
                  jflow resolve <file.jflow> [--refresh]  complete intents with rules/AI and write <file>.lock
                  jflow explain <file.jflow> [--json]      show each intent and the code that implements it
                  jflow version

                AI (optional, only for 'resolve'):
                  JFLOW_AI_URL    OpenAI-compatible base URL, e.g. https://api.openai.com/v1
                  JFLOW_AI_KEY    API key
                  JFLOW_AI_MODEL  model name (default gpt-4o-mini)

                Host interop (trusted programs only):
                  --allow-host-interop  enable Java, Go and service-loaded foreign bridges

                POSIX launcher options (before the command):
                  --class-path <paths>            add local JARs or class directories
                  --module-path <paths>           add JPMS modules
                  --add-modules <names>           root modules (default ALL-MODULE-PATH with a module path)
                  --native-library-path <paths>   set java.library.path for JNI wrappers
                  --enable-native-access <names>  native access for modules or ALL-UNNAMED
                  These JVM options require --allow-host-interop before the command.
                  --native                        use target/jflow-native (build with bin/jflow-native-build)""".formatted(JFlow.VERSION));
    }
}
