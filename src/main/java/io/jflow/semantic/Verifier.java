package io.jflow.semantic;

import io.jflow.ast.Expr;
import io.jflow.ast.Program;
import io.jflow.ast.Stmt;
import io.jflow.diag.Diagnostic;
import io.jflow.interop.Bridges;
import io.jflow.interop.ForeignBridge;
import io.jflow.runtime.Builtins;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Static checks performed before anything runs. The verifier is the
 * compiler's "judge": code written by a person and code proposed by an AI are
 * checked by exactly the same rules, and the structured diagnostics it produces
 * are what the AI repair loop feeds back to the model.
 *
 * <ul>
 *   <li>V001 'return' outside a function or intent</li>
 *   <li>V002 'stop'/'skip' outside a loop</li>
 *   <li>V003 duplicate function or intent name</li>
 *   <li>V004 unknown name</li>
 *   <li>V005 intent declared inside another block</li>
 *   <li>V006 'ensure' outside an intent</li>
 *   <li>V007 a sentence that has no effect</li>
 *   <li>V008 unknown foreign language in 'use'</li>
 *   <li>V009 wrong number of values passed to a function</li>
 * </ul>
 */
public final class Verifier {

    private final Bridges bridges;
    private final Set<String> languages;
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final Map<String, Integer> arities = new HashMap<>();
    private final Set<String> intentNames = new HashSet<>();

    public Verifier(Bridges bridges) {
        this.bridges = bridges;
        this.languages = bridges.languages();
    }

    public Verifier() {
        this(new Bridges());
    }

    public static List<Diagnostic> verify(Program program, Bridges bridges) {
        return new Verifier(bridges).check(program);
    }

    public List<Diagnostic> check(Program program) {
        diagnostics.clear();
        arities.clear();
        intentNames.clear();
        Set<String> globals = new HashSet<>(Builtins.all().keySet());
        collectNames(program.statements(), globals);
        Set<String> seen = new HashSet<>();
        for (Stmt s : program.statements()) {
            String name = null;
            int arity = 0;
            if (s instanceof Stmt.FunctionDef f) {
                name = f.name();
                arity = f.params().size();
            } else if (s instanceof Stmt.Intent i && i.name() != null) {
                name = i.name();
                arity = i.params().size();
                intentNames.add(name);
            }
            if (name != null) {
                if (!seen.add(name)) {
                    error("V003", s.line(), "'" + name + "' is defined more than once",
                            "Give each function and intent a different name.");
                }
                arities.put(name, arity);
            }
        }
        block(program.statements(), new Scope(globals, null), new Context(false, false, false, true));
        diagnostics.sort((a, b) -> Integer.compare(a.line(), b.line()));
        return List.copyOf(diagnostics);
    }

    private record Context(boolean inFunction, boolean inLoop, boolean inIntent, boolean topLevel) {
        Context loop() {
            return new Context(inFunction, true, inIntent, false);
        }

        Context nested() {
            return new Context(inFunction, inLoop, inIntent, false);
        }
    }

    private record Scope(Set<String> names, Scope parent) {
        boolean has(String n) {
            return names.contains(n) || (parent != null && parent.has(n));
        }

        void all(Set<String> into) {
            into.addAll(names);
            if (parent != null) {
                parent.all(into);
            }
        }
    }

    /** Names bound anywhere in this function body (blocks do not create scopes). */
    private void collectNames(List<Stmt> stmts, Set<String> into) {
        for (Stmt s : stmts) {
            if (s instanceof Stmt.Let l) {
                into.add(l.name());
            } else if (s instanceof Stmt.Set st) {
                into.add(st.name());
            } else if (s instanceof Stmt.Ask a) {
                into.add(a.name());
            } else if (s instanceof Stmt.ForEach f) {
                into.add(f.variable());
                collectNames(f.body(), into);
            } else if (s instanceof Stmt.CountLoop c) {
                into.add(c.variable());
                collectNames(c.body(), into);
            } else if (s instanceof Stmt.FunctionDef f) {
                into.add(f.name());
            } else if (s instanceof Stmt.Intent i) {
                if (i.name() != null) {
                    into.add(i.name());
                } else {
                    collectNames(i.body(), into);
                }
            } else if (s instanceof Stmt.Use u) {
                into.add(u.alias() != null ? u.alias() : defaultAlias(u));
            } else if (s instanceof Stmt.If i) {
                collectNames(i.then(), into);
                collectNames(i.otherwise(), into);
            } else if (s instanceof Stmt.RepeatTimes r) {
                collectNames(r.body(), into);
            } else if (s instanceof Stmt.While w) {
                collectNames(w.body(), into);
            } else if (s instanceof Stmt.Attempt a) {
                if (a.errorName() != null) {
                    into.add(a.errorName());
                }
                collectNames(a.body(), into);
                collectNames(a.handler(), into);
            }
        }
    }

    private String defaultAlias(Stmt.Use u) {
        ForeignBridge b = bridges.get(u.language());
        return b != null ? b.defaultAlias(u.path()) : ForeignBridge.lastSegment(u.path());
    }

    private void block(List<Stmt> stmts, Scope scope, Context ctx) {
        for (Stmt s : stmts) {
            stmt(s, scope, ctx);
        }
    }

    private void stmt(Stmt s, Scope scope, Context ctx) {
        if (s instanceof Stmt.Let l) {
            expr(l.value(), scope);
        } else if (s instanceof Stmt.Set st) {
            expr(st.value(), scope);
        } else if (s instanceof Stmt.SetItem si) {
            expr(si.target(), scope);
            expr(si.index(), scope);
            expr(si.value(), scope);
        } else if (s instanceof Stmt.Change c) {
            name(c.name(), s.line(), scope);
            expr(c.amount(), scope);
        } else if (s instanceof Stmt.Say say) {
            say.values().forEach(v -> expr(v, scope));
        } else if (s instanceof Stmt.Ask a) {
            expr(a.prompt(), scope);
        } else if (s instanceof Stmt.If i) {
            expr(i.condition(), scope);
            block(i.then(), scope, ctx.nested());
            block(i.otherwise(), scope, ctx.nested());
        } else if (s instanceof Stmt.RepeatTimes r) {
            expr(r.count(), scope);
            block(r.body(), scope, ctx.loop());
        } else if (s instanceof Stmt.While w) {
            expr(w.condition(), scope);
            block(w.body(), scope, ctx.loop());
        } else if (s instanceof Stmt.ForEach f) {
            expr(f.iterable(), scope);
            block(f.body(), scope, ctx.loop());
        } else if (s instanceof Stmt.CountLoop c) {
            expr(c.from(), scope);
            expr(c.to(), scope);
            if (c.step() != null) {
                expr(c.step(), scope);
            }
            block(c.body(), scope, ctx.loop());
        } else if (s instanceof Stmt.Stop || s instanceof Stmt.Skip) {
            if (!ctx.inLoop()) {
                error("V002", s.line(), "'" + (s instanceof Stmt.Stop ? "stop" : "skip")
                        + "' can only be used inside a loop", null);
            }
        } else if (s instanceof Stmt.FunctionDef f) {
            function(f.params(), f.body(), List.of(), List.of(), scope, false);
        } else if (s instanceof Stmt.Return r) {
            if (!ctx.inFunction()) {
                error("V001", s.line(), "'return' can only be used inside a function or named intent",
                        "To show a value, use 'say'.");
            }
            if (r.value() != null) {
                expr(r.value(), scope);
            }
        } else if (s instanceof Stmt.AddTo a) {
            expr(a.value(), scope);
            expr(a.target(), scope);
        } else if (s instanceof Stmt.RemoveFrom r) {
            expr(r.value(), scope);
            expr(r.target(), scope);
        } else if (s instanceof Stmt.ExprStmt e) {
            if (!(e.expr() instanceof Expr.Call)) {
                error("V007", s.line(), "This sentence computes a value but does nothing with it",
                        "Use 'say ...' to show it or 'let name be ...' to keep it.");
            }
            expr(e.expr(), scope);
        } else if (s instanceof Stmt.Use u) {
            if (!languages.contains(u.language())) {
                error("V008", s.line(), "Cannot use '" + u.language() + "' code: no such bridge",
                        "Available: " + String.join(", ", languages));
            }
        } else if (s instanceof Stmt.Contract c) {
            if (c.ensure() && !ctx.inIntent()) {
                error("V006", s.line(), "'ensure' only makes sense inside an intent",
                        "Use 'require' to check a condition here.");
            }
            expr(c.condition(), scope);
            if (c.message() != null) {
                expr(c.message(), scope);
            }
        } else if (s instanceof Stmt.Attempt a) {
            block(a.body(), scope, ctx.nested());
            block(a.handler(), scope, ctx.nested());
        } else if (s instanceof Stmt.Fail f) {
            expr(f.message(), scope);
        } else if (s instanceof Stmt.Example e) {
            if (!ctx.topLevel() || !intentNames.contains(e.intent())) {
                error("V010", e.line(), "An example must be at the top level and call a named intent", null);
            }
            expr(new Expr.Call(new Expr.Variable(e.intent(), e.line()), e.args(), e.line()), scope);
            expr(e.expected(), scope);
        } else if (s instanceof Stmt.Intent i) {
            if (!ctx.topLevel()) {
                error("V005", s.line(), "Intents must be declared at the top level of a file", null);
            }
            if (i.name() != null) {
                function(i.params(), i.body(), i.requires(), i.ensures(), scope, true);
            } else {
                Context ic = new Context(ctx.inFunction(), ctx.inLoop(), true, false);
                i.requires().forEach(c -> stmt(c, scope, ic));
                block(i.body(), scope, ic);
                i.ensures().forEach(c -> stmt(c, scope, ic));
            }
        }
    }

    private void function(List<String> params, List<Stmt> body, List<Stmt.Contract> requires,
                          List<Stmt.Contract> ensures, Scope outer, boolean intent) {
        Set<String> locals = new HashSet<>(params);
        collectNames(body, locals);
        Scope scope = new Scope(locals, outer);
        Context ctx = new Context(true, false, intent, false);
        requires.forEach(c -> stmt(c, scope, ctx));
        block(body, scope, ctx);
        if (!ensures.isEmpty()) {
            Set<String> withResult = new HashSet<>(Set.of("result"));
            Scope ensureScope = new Scope(withResult, scope);
            ensures.forEach(c -> stmt(c, ensureScope, ctx));
        }
    }

    private void name(String n, int line, Scope scope) {
        if (scope.has(n)) {
            return;
        }
        Set<String> known = new HashSet<>();
        scope.all(known);
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String k : known) {
            int d = levenshtein(n.toLowerCase(), k.toLowerCase());
            if (d < bestDistance || (d == bestDistance && best != null && k.compareTo(best) < 0)) {
                best = k;
                bestDistance = d;
            }
        }
        String hint = best != null && bestDistance <= Math.max(n.length() <= 3 ? 1 : 2, n.length() / 3)
                ? "Did you mean '" + best + "'?"
                : "Give it a value first, e.g. 'let " + n + " be ...'.";
        error("V004", line, "I don't know what '" + n + "' is", hint);
    }

    private void expr(Expr e, Scope scope) {
        if (e instanceof Expr.Variable v) {
            name(v.name(), v.line(), scope);
        } else if (e instanceof Expr.Interpolation i) {
            i.parts().forEach(p -> expr(p, scope));
        } else if (e instanceof Expr.Binary b) {
            expr(b.left(), scope);
            expr(b.right(), scope);
        } else if (e instanceof Expr.Unary u) {
            expr(u.operand(), scope);
        } else if (e instanceof Expr.ListLiteral l) {
            l.items().forEach(x -> expr(x, scope));
        } else if (e instanceof Expr.MapLiteral m) {
            m.keys().forEach(x -> expr(x, scope));
            m.values().forEach(x -> expr(x, scope));
        } else if (e instanceof Expr.Index ix) {
            expr(ix.target(), scope);
            expr(ix.index(), scope);
        } else if (e instanceof Expr.Member m) {
            expr(m.target(), scope);
        } else if (e instanceof Expr.Call c) {
            expr(c.callee(), scope);
            c.args().forEach(x -> expr(x, scope));
            if (c.callee() instanceof Expr.Variable v && arities.containsKey(v.name())
                    && !isShadowed(v.name(), scope)) {
                int expected = arities.get(v.name());
                if (expected != c.args().size()) {
                    error("V009", c.line(), "'" + v.name() + "' needs " + expected + " value(s) but is given "
                            + c.args().size(), null);
                }
            }
        } else if (e instanceof Expr.New n) {
            expr(n.type(), scope);
            n.args().forEach(x -> expr(x, scope));
        }
    }

    private static boolean isShadowed(String name, Scope scope) {
        for (Scope s = scope; s != null && s.parent() != null; s = s.parent()) {
            if (s.names().contains(name)) {
                return true;
            }
        }
        return false;
    }

    private void error(String code, int line, String message, String hint) {
        diagnostics.add(new Diagnostic(code, line, 0, message, hint));
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
