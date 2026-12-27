package io.jflow.intent;

import io.jflow.ast.Program;
import io.jflow.ast.Stmt;
import io.jflow.diag.Diagnostic;
import io.jflow.diag.JFlowException;
import io.jflow.interop.Bridges;
import io.jflow.parser.Parser;
import io.jflow.runtime.Builtins;
import io.jflow.semantic.Verifier;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Completes every intent of a program: <b>AI proposes, the compiler decides.</b>
 *
 * <p>For each intent without a hand-written body the engine looks, in order,
 * at the lock file, then at each configured resolver. Every proposal is parsed
 * and verified exactly like hand-written code; rejected proposals are sent back
 * to the resolver with the diagnostics (up to {@link #MAX_ATTEMPTS} times).
 * Only resolvers marked {@linkplain IntentResolver#deterministic()
 * deterministic} are used unless {@code generative} is true, so a normal build
 * never calls a model.
 */
public final class IntentEngine {

    public static final int MAX_ATTEMPTS = 3;

    /** How an intent got its body. */
    public enum Status { WRITTEN, LOCKED, RESOLVED, UNRESOLVED }

    /** What happened to one intent. */
    public record Report(Stmt.Intent intent, String key, Status status, String resolver, String source,
                         List<Diagnostic> problems) {
    }

    /** The completed program plus a report per intent. */
    public record Result(Program program, List<Report> reports, boolean lockChanged) {

        public List<Report> unresolved() {
            return reports.stream().filter(r -> r.status() == Status.UNRESOLVED).toList();
        }
    }

    private final Bridges bridges;
    private final List<IntentResolver> resolvers;

    public IntentEngine(Bridges bridges, List<IntentResolver> resolvers) {
        this.bridges = bridges;
        this.resolvers = List.copyOf(resolvers);
    }

    /**
     * @param lock       accepted implementations; updated in memory when {@code generative}
     * @param generative allow non-deterministic resolvers (AI) and record results in the lock
     * @param refresh    ignore existing lock entries
     */
    public Result resolve(Program program, LockFile lock, boolean generative, boolean refresh) {
        return resolve(program, lock, generative, refresh, null);
    }

    /** Checks a candidate in place of a named intent's body, without using AI or changing the lock. */
    public Result resolveWithCandidate(Program program, LockFile lock, String name, String source) {
        for (int i = 0; i < program.statements().size(); i++) {
            if (program.statements().get(i) instanceof Stmt.Intent intent && name.equals(intent.name())) {
                return resolve(program, lock, false, false, new Candidate(i, source));
            }
        }
        throw new JFlowException("I006", 0, 0, "No top-level intent named '" + name + "'",
                "Use 'jflow explain' to list the program's intents.");
    }

    private record Candidate(int index, String source) {
    }

    private Result resolve(Program program, LockFile lock, boolean generative, boolean refresh, Candidate candidate) {
        List<Stmt> statements = new ArrayList<>(program.statements());
        List<Report> reports = new ArrayList<>();
        Set<String> globals = globalNames(statements);
        boolean changed = false;
        Set<String> liveKeys = new HashSet<>();
        for (int i = 0; i < statements.size(); i++) {
            if (!(statements.get(i) instanceof Stmt.Intent intent)) {
                continue;
            }
            String key = key(intent);
            liveKeys.add(key);
            if (candidate != null && candidate.index() == i) {
                List<Diagnostic> problems = check(program.withStatements(List.copyOf(statements)), i, intent,
                        candidate.source());
                if (!problems.isEmpty()) {
                    throw new JFlowException(problems);
                }
                statements.set(i, intent.withBody(Parser.parseStatementsAt(candidate.source(), intent.line())));
                reports.add(new Report(intent, key, Status.RESOLVED, "candidate", candidate.source(), List.of()));
                continue;
            }
            if (intent.isResolved()) {
                reports.add(new Report(intent, key, Status.WRITTEN, "author", null, List.of()));
                continue;
            }
            Set<String> known = new HashSet<>(globals);
            known.addAll(intent.params());
            ResolutionRequest request = ResolutionRequest.initial(intent, known);
            Program current = program.withStatements(List.copyOf(statements));
            Report report = null;
            LockFile.Entry locked = refresh ? null : lock.get(key);
            if (locked != null) {
                List<Diagnostic> problems = check(current, i, intent, locked.source());
                if (problems.isEmpty()) {
                    report = new Report(intent, key, Status.LOCKED, locked.resolver(), locked.source(), List.of());
                } else if (!generative) {
                    throw new JFlowException(List.of(new Diagnostic("I003", intent.line(), 0,
                            "The locked implementation of intent " + intent.displayName() + " no longer compiles: "
                                    + problems.get(0).message(),
                            "Run 'jflow resolve --refresh' to regenerate it.")));
                }
            }
            List<Diagnostic> lastProblems = List.of();
            for (IntentResolver resolver : resolvers) {
                if (report != null) {
                    break;
                }
                if (!resolver.deterministic() && !generative) {
                    continue;
                }
                ResolutionRequest attemptRequest = request;
                for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                    Optional<String> proposal;
                    try {
                        proposal = resolver.propose(attemptRequest);
                    } catch (RuntimeException e) {
                        lastProblems = List.of(new Diagnostic("I004", intent.line(), 0,
                                resolver.name() + " failed: " + e.getMessage(), null));
                        break;
                    }
                    if (proposal.isEmpty()) {
                        break;
                    }
                    String source = proposal.get().strip();
                    List<Diagnostic> problems = check(current, i, intent, source);
                    if (problems.isEmpty()) {
                        report = new Report(intent, key, Status.RESOLVED, resolver.name(), source, List.of());
                        break;
                    }
                    lastProblems = problems;
                    attemptRequest = request.repair(source, problems);
                }
            }
            if (report == null) {
                reports.add(new Report(intent, key, Status.UNRESOLVED, null, null, lastProblems));
                continue;
            }
            statements.set(i, intent.withBody(Parser.parseStatementsAt(report.source(), intent.line())));
            reports.add(report);
            if (generative && report.status() == Status.RESOLVED) {
                LockFile.Entry old = lock.get(key);
                if (old == null || !old.source().equals(report.source())) {
                    lock.put(new LockFile.Entry(key, intent.name(), intent.goal(), report.resolver(), report.source()));
                    changed = true;
                }
            }
        }
        if (generative) {
            changed |= lock.retain(liveKeys);
        }
        return new Result(program.withStatements(List.copyOf(statements)), List.copyOf(reports), changed);
    }

    /** Parses and verifies a proposed body in the context of the whole program. */
    List<Diagnostic> check(Program program, int index, Stmt.Intent intent, String source) {
        List<Stmt> body;
        try {
            body = Parser.parseStatementsAt(source, intent.line());
        } catch (JFlowException e) {
            return e.diagnostics();
        }
        if (body.isEmpty()) {
            return List.of(new Diagnostic("I001", intent.line(), 0, "The proposed implementation is empty", null));
        }
        List<Diagnostic> forbidden = new ArrayList<>();
        forbid(body, forbidden);
        if (!forbidden.isEmpty()) {
            return forbidden;
        }
        List<Diagnostic> before = Verifier.verify(program, bridges);
        List<Stmt> statements = new ArrayList<>(program.statements());
        statements.set(index, intent.withBody(body));
        List<Diagnostic> after = Verifier.verify(program.withStatements(statements), bridges);
        return newProblems(before, after);
    }

    private static void forbid(List<Stmt> body, List<Diagnostic> out) {
        for (Stmt s : body) {
            if (s instanceof Stmt.Use || s instanceof Stmt.Intent || s instanceof Stmt.FunctionDef
                    || s instanceof Stmt.Example) {
                out.add(new Diagnostic("I002", s.line(), 0,
                        "An intent implementation may not contain 'use', 'define', 'intent' or 'example'",
                        "Imports and declarations belong to the program, not to generated code."));
            } else if (s instanceof Stmt.If i) {
                forbid(i.then(), out);
                forbid(i.otherwise(), out);
            } else if (s instanceof Stmt.RepeatTimes r) {
                forbid(r.body(), out);
            } else if (s instanceof Stmt.While w) {
                forbid(w.body(), out);
            } else if (s instanceof Stmt.ForEach f) {
                forbid(f.body(), out);
            } else if (s instanceof Stmt.CountLoop c) {
                forbid(c.body(), out);
            } else if (s instanceof Stmt.Attempt a) {
                forbid(a.body(), out);
                forbid(a.handler(), out);
            }
        }
    }

    /** Diagnostics present after the substitution that were not there before. */
    private static List<Diagnostic> newProblems(List<Diagnostic> before, List<Diagnostic> after) {
        Map<String, Integer> seen = new HashMap<>();
        for (Diagnostic d : before) {
            seen.merge(d.code() + "|" + d.message(), 1, Integer::sum);
        }
        List<Diagnostic> out = new ArrayList<>();
        for (Diagnostic d : after) {
            String k = d.code() + "|" + d.message();
            int n = seen.getOrDefault(k, 0);
            if (n > 0) {
                seen.put(k, n - 1);
            } else {
                out.add(d);
            }
        }
        return out;
    }

    private Set<String> globalNames(List<Stmt> statements) {
        Set<String> names = new HashSet<>(Builtins.all().keySet());
        for (Stmt s : statements) {
            if (s instanceof Stmt.Let l) {
                names.add(l.name());
            } else if (s instanceof Stmt.Set st) {
                names.add(st.name());
            } else if (s instanceof Stmt.FunctionDef f) {
                names.add(f.name());
            } else if (s instanceof Stmt.Intent i && i.name() != null) {
                names.add(i.name());
            } else if (s instanceof Stmt.Use u) {
                var bridge = bridges.get(u.language());
                names.add(u.alias() != null ? u.alias()
                        : bridge != null ? bridge.defaultAlias(u.path()) : u.path());
            }
        }
        return names;
    }

    /** Stable identity of an intent: changes when its name, inputs, goal or contracts change. */
    public static String key(Stmt.Intent intent) {
        StringBuilder sb = new StringBuilder("jflow-intent-v1\n");
        sb.append(intent.name() == null ? "" : intent.name()).append('\n');
        sb.append(String.join(",", intent.params())).append('\n');
        sb.append(ResolutionRequest.normalize(intent.goal())).append('\n');
        intent.requires().forEach(c -> sb.append("require ").append(c.text()).append('\n'));
        intent.ensures().forEach(c -> sb.append("ensure ").append(c.text()).append('\n'));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
