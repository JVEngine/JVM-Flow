package io.jflow.runtime;

import io.jflow.ast.Expr;
import io.jflow.ast.Program;
import io.jflow.ast.Stmt;
import io.jflow.diag.JFlowException;
import io.jflow.interop.Bridges;
import io.jflow.interop.ForeignBridge;
import io.jflow.interop.ForeignRef;
import io.jflow.interop.JavaBridge;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The reference interpreter: executes a verified, fully resolved program.
 * It defines JFlow's semantics; any future backend (e.g. JVM bytecode) must
 * agree with it.
 */
public final class Interpreter {

    private final Environment globals = new Environment(null);
    private final PrintStream out;
    private final InputStream inStream;
    private BufferedReader in;
    private final Bridges bridges;

    public Interpreter(PrintStream out, InputStream in, Bridges bridges) {
        this.out = out;
        this.inStream = in;
        this.bridges = bridges;
        Builtins.all().forEach(globals::define);
    }

    public Interpreter(PrintStream out) {
        this(out, System.in, new Bridges());
    }

    public Environment globals() {
        return globals;
    }

    /** Runs a program, converting runtime failures into {@link JFlowException}. */
    public void run(Program program) {
        execute(() -> {
            executeBody(program.statements(), globals);
            return null;
        });
    }

    /** Executes top-level initialization and calls one named intent. */
    public Object runIntent(Program program, String name, List<?> args) {
        return execute(() -> {
            boolean declared = program.statements().stream()
                    .anyMatch(s -> s instanceof Stmt.Intent intent && name.equals(intent.name()));
            if (!declared) {
                throw new RuntimeError("No top-level intent named '" + name + "'");
            }
            executeBody(program.statements(), globals);
            if (!(globals.get(name) instanceof UserFunction intent) || intent.intent == null
                    || !name.equals(intent.name())) {
                throw new RuntimeError("'" + name + "' no longer refers to its named intent");
            }
            return callFunction(intent, args.stream().map(Values::normalize).toList());
        });
    }

    /** Runs one example after normal initialization in this fresh interpreter. */
    public ExampleResult runExample(Program program, Stmt.Example example) {
        return (ExampleResult) execute(() -> {
            executeBody(program.statements(), globals);
            Object expected = snapshotExampleValue(eval(example.expected(), globals), new IdentityHashMap<>());
            String name = example.intent();
            if (!(globals.get(name) instanceof UserFunction intent) || intent.intent == null
                    || !name.equals(intent.name())) {
                throw new RuntimeError("'" + name + "' no longer refers to its named intent").atLine(example.line());
            }
            Object actual = callFunction(intent, evalAll(example.args(), globals));
            return new ExampleResult(Values.equal(expected, actual), Values.repr(expected), Values.repr(actual));
        });
    }

    public record ExampleResult(boolean passed, String expected, String actual) {
    }

    private static Object snapshotExampleValue(Object value, IdentityHashMap<Object, Boolean> visiting) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (visiting.put(value, true) != null) {
            throw new RuntimeError("An example's expected value cannot contain cycles");
        }
        try {
            if (value instanceof List<?> list) {
                List<Object> copy = new ArrayList<>();
                for (Object element : list) {
                    copy.add(snapshotExampleValue(element, visiting));
                }
                return copy;
            }
            if (value instanceof Map<?, ?> map) {
                Map<Object, Object> copy = new LinkedHashMap<>();
                for (var entry : map.entrySet()) {
                    copy.put(entry.getKey(), snapshotExampleValue(entry.getValue(), visiting));
                }
                return copy;
            }
            throw new RuntimeError("An example's expected value must be JFlow data, not " + Values.typeName(value));
        } finally {
            visiting.remove(value);
        }
    }

    private Object execute(Supplier<Object> action) {
        try {
            return action.get();
        } catch (RuntimeError e) {
            throw new JFlowException("R001", e.line(), 0, e.getMessage(), null);
        } catch (StackOverflowError e) {
            throw new JFlowException("R002", 0, 0, "The program called itself too deeply (endless recursion?)",
                    "Make sure every recursive function has a case that stops.");
        } catch (ReturnSignal | LoopSignal s) {
            throw new JFlowException("R003", 0, 0, "'return', 'stop' or 'skip' used in the wrong place", null);
        } finally {
            out.flush();
        }
    }

    // ------------------------------------------------------------ control flow

    private static final class ReturnSignal extends RuntimeException {
        final transient Object value;

        ReturnSignal(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    private static final class LoopSignal extends RuntimeException {
        final boolean isBreak;

        LoopSignal(boolean isBreak) {
            super(null, null, false, false);
            this.isBreak = isBreak;
        }
    }

    private static final LoopSignal BREAK = new LoopSignal(true);
    private static final LoopSignal CONTINUE = new LoopSignal(false);

    // ---------------------------------------------------------------- functions

    /** A user-defined function, or a named intent (a function with a goal and contracts). */
    final class UserFunction implements JFlowCallable {
        private final String name;
        private final List<String> params;
        private final List<Stmt> body;
        private final Environment closure;
        private final Stmt.Intent intent;

        UserFunction(String name, List<String> params, List<Stmt> body, Environment closure, Stmt.Intent intent) {
            this.name = name;
            this.params = params;
            this.body = body;
            this.closure = closure;
            this.intent = intent;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int arity() {
            return params.size();
        }

        @Override
        public Object call(Interpreter interpreter, List<Object> args) {
            Environment env = new Environment(closure);
            for (int i = 0; i < params.size(); i++) {
                env.define(params.get(i), args.get(i));
            }
            if (intent != null) {
                checkContracts(intent.requires(), env, intent);
            }
            Object result = null;
            try {
                executeBody(body, env);
            } catch (ReturnSignal r) {
                result = r.value;
            }
            if (intent != null && !intent.ensures().isEmpty()) {
                env.define("result", result);
                checkContracts(intent.ensures(), env, intent);
            }
            return result;
        }

        @Override
        public String toString() {
            return (intent != null ? "intent " : "function ") + name;
        }
    }

    public Object callFunction(JFlowCallable f, List<Object> args) {
        if (f.arity() >= 0 && f.arity() != args.size()) {
            String detail = f instanceof UserFunction uf && !uf.params.isEmpty()
                    ? " (" + String.join(", ", uf.params) + ")" : "";
            throw new RuntimeError("'" + f.name() + "' needs " + f.arity() + " value(s)" + detail
                    + " but was given " + args.size());
        }
        return f.call(this, args);
    }

    private void checkContracts(List<Stmt.Contract> contracts, Environment env, Stmt.Intent intent) {
        for (Stmt.Contract c : contracts) {
            checkContract(c, env, intent);
        }
    }

    private void checkContract(Stmt.Contract c, Environment env, Stmt.Intent intent) {
        try {
            if (Values.truthy(eval(c.condition(), env), "The condition '" + c.text() + "'")) {
                return;
            }
        } catch (RuntimeError e) {
            throw e.atLine(c.line());
        }
        String message;
        if (c.message() != null) {
            message = Values.text(eval(c.message(), env));
        } else if (c.ensure()) {
            message = "Intent " + intent.displayName() + " promised that '" + c.text() + "', but it was not true";
        } else {
            message = (intent != null ? "Intent " + intent.displayName() + " requires" : "Required")
                    + " that '" + c.text() + "', but it was not true";
        }
        throw new RuntimeError(message).atLine(c.line());
    }

    // --------------------------------------------------------------- statements

    private void hoist(List<Stmt> stmts, Environment env) {
        for (Stmt s : stmts) {
            if (s instanceof Stmt.FunctionDef f) {
                env.define(f.name(), new UserFunction(f.name(), f.params(), f.body(), env, null));
            } else if (s instanceof Stmt.Intent i && i.name() != null) {
                env.define(i.name(), new UserFunction(i.name(), i.params(), i.body(), env, i));
            }
        }
    }

    void executeBody(List<Stmt> stmts, Environment env) {
        hoist(stmts, env);
        executeBlock(stmts, env);
    }

    private void executeBlock(List<Stmt> stmts, Environment env) {
        for (Stmt s : stmts) {
            execute(s, env);
        }
    }

    private void execute(Stmt s, Environment env) {
        try {
            executeUnchecked(s, env);
        } catch (RuntimeError e) {
            throw e.atLine(s.line());
        } catch (ClassCastException | IndexOutOfBoundsException | UnsupportedOperationException
                 | ArithmeticException | IllegalArgumentException | IllegalStateException e) {
            throw new RuntimeError(e.getClass().getSimpleName() + ": " + e.getMessage(), e).atLine(s.line());
        }
    }

    @SuppressWarnings("unchecked")
    private void executeUnchecked(Stmt s, Environment env) {
        if (s instanceof Stmt.Let l) {
            env.define(l.name(), eval(l.value(), env));
        } else if (s instanceof Stmt.Set st) {
            env.assign(st.name(), eval(st.value(), env));
        } else if (s instanceof Stmt.SetItem si) {
            setItem(eval(si.target(), env), eval(si.index(), env), eval(si.value(), env));
        } else if (s instanceof Stmt.Change c) {
            Object current = env.get(c.name());
            Object amount = eval(c.amount(), env);
            env.assign(c.name(), c.increase() ? Values.add(current, amount) : Values.subtract(current, amount));
        } else if (s instanceof Stmt.Say say) {
            List<String> parts = new ArrayList<>();
            for (Expr e : say.values()) {
                parts.add(Values.text(eval(e, env)));
            }
            out.println(String.join(" ", parts));
        } else if (s instanceof Stmt.Ask a) {
            out.print(Values.text(eval(a.prompt(), env)) + " ");
            out.flush();
            env.assign(a.name(), readLine());
        } else if (s instanceof Stmt.If i) {
            if (Values.truthy(eval(i.condition(), env), "The condition of 'if'")) {
                executeBlock(i.then(), env);
            } else {
                executeBlock(i.otherwise(), env);
            }
        } else if (s instanceof Stmt.RepeatTimes r) {
            long n = Values.toWhole(eval(r.count(), env), "The number of repetitions");
            for (long k = 0; k < n; k++) {
                if (!loopIteration(r.body(), env)) {
                    break;
                }
            }
        } else if (s instanceof Stmt.While w) {
            while (Values.truthy(eval(w.condition(), env), "The loop condition") != w.until()) {
                if (!loopIteration(w.body(), env)) {
                    break;
                }
            }
        } else if (s instanceof Stmt.ForEach f) {
            for (Object item : iterate(eval(f.iterable(), env))) {
                env.define(f.variable(), item);
                if (!loopIteration(f.body(), env)) {
                    break;
                }
            }
        } else if (s instanceof Stmt.CountLoop c) {
            countLoop(c, env);
        } else if (s instanceof Stmt.Stop) {
            throw BREAK;
        } else if (s instanceof Stmt.Skip) {
            throw CONTINUE;
        } else if (s instanceof Stmt.FunctionDef f) {
            env.define(f.name(), new UserFunction(f.name(), f.params(), f.body(), env, null));
        } else if (s instanceof Stmt.Return r) {
            throw new ReturnSignal(r.value() == null ? null : eval(r.value(), env));
        } else if (s instanceof Stmt.AddTo a) {
            Object value = eval(a.value(), env);
            Object target = eval(a.target(), env);
            if (target instanceof Collection<?> c) {
                ((Collection<Object>) c).add(value);
            } else {
                throw new RuntimeError("Can only add to a list, not to " + Values.typeName(target));
            }
        } else if (s instanceof Stmt.RemoveFrom r) {
            Object value = eval(r.value(), env);
            Object target = eval(r.target(), env);
            remove(target, value);
        } else if (s instanceof Stmt.ExprStmt e) {
            eval(e.expr(), env);
        } else if (s instanceof Stmt.Use u) {
            ForeignBridge bridge = bridges.get(u.language());
            if (bridge == null) {
                throw new RuntimeError("There is no bridge for '" + u.language() + "'; available: "
                        + String.join(", ", bridges.languages()));
            }
            ForeignRef ref = bridge.load(u.path());
            env.define(u.alias() != null ? u.alias() : bridge.defaultAlias(u.path()), ref);
        } else if (s instanceof Stmt.Contract c) {
            checkContract(c, env, null);
        } else if (s instanceof Stmt.Attempt a) {
            try {
                executeBlock(a.body(), env);
            } catch (RuntimeError e) {
                if (a.errorName() != null) {
                    env.define(a.errorName(), e.getMessage());
                }
                executeBlock(a.handler(), env);
            }
        } else if (s instanceof Stmt.Fail f) {
            throw new RuntimeError(Values.text(eval(f.message(), env)));
        } else if (s instanceof Stmt.Example) {
            // Examples are metadata during normal execution.
        } else if (s instanceof Stmt.Intent i) {
            if (!i.isResolved()) {
                throw new RuntimeError("Intent " + i.displayName() + " has no implementation yet");
            }
            if (i.name() == null) {
                checkContracts(i.requires(), env, i);
                executeBlock(i.body(), env);
                checkContracts(i.ensures(), env, i);
            }
        } else {
            throw new IllegalStateException("Unknown statement " + s);
        }
    }

    /** Runs one loop iteration; returns false when the loop should stop. */
    private boolean loopIteration(List<Stmt> body, Environment env) {
        try {
            executeBlock(body, env);
            return true;
        } catch (LoopSignal sig) {
            return !sig.isBreak;
        }
    }

    private void countLoop(Stmt.CountLoop c, Environment env) {
        Object from = eval(c.from(), env);
        Object to = eval(c.to(), env);
        Object step = c.step() == null ? null : eval(c.step(), env);
        if (!(from instanceof Number) || !(to instanceof Number) || (step != null && !(step instanceof Number))) {
            throw new RuntimeError("'count' needs numbers for from, to and by");
        }
        if (step == null) {
            step = Values.compare(from, to) <= 0 ? 1L : -1L;
        }
        if (((Number) step).doubleValue() == 0) {
            throw new RuntimeError("'count ... by 0' would never finish");
        }
        boolean up = ((Number) step).doubleValue() > 0;
        Object i = from;
        while (up ? Values.compare(i, to) <= 0 : Values.compare(i, to) >= 0) {
            env.define(c.variable(), i);
            if (!loopIteration(c.body(), env)) {
                break;
            }
            i = Values.add(i, step);
        }
    }

    private String readLine() {
        try {
            if (in == null) {
                in = new BufferedReader(new InputStreamReader(inStream, StandardCharsets.UTF_8));
            }
            String line = in.readLine();
            return line == null ? "" : line;
        } catch (IOException e) {
            throw new RuntimeError("Could not read input: " + e.getMessage());
        }
    }

    private static List<Object> iterate(Object v) {
        if (v instanceof Collection<?> c) {
            return new ArrayList<>(c);
        }
        if (v instanceof Map<?, ?> m) {
            return new ArrayList<>(m.keySet());
        }
        if (v instanceof String s) {
            List<Object> out = new ArrayList<>();
            s.codePoints().forEach(cp -> out.add(new String(Character.toChars(cp))));
            return out;
        }
        if (v instanceof Iterable<?> it) {
            List<Object> out = new ArrayList<>();
            it.forEach(o -> out.add(Values.normalize(o)));
            return out;
        }
        Object asList = JavaBridge.fromJava(v);
        if (asList instanceof List<?> l) {
            return new ArrayList<>(l);
        }
        throw new RuntimeError("Cannot go through each item of " + Values.typeName(v) + " " + Values.repr(v));
    }

    @SuppressWarnings("unchecked")
    private static void setItem(Object target, Object index, Object value) {
        if (target instanceof List<?> l) {
            int i = position(index, l.size());
            ((List<Object>) l).set(i, value);
        } else if (target instanceof Map<?, ?> m) {
            ((Map<Object, Object>) m).put(index instanceof String ? index : Values.text(index), value);
        } else {
            throw new RuntimeError("Cannot set an item of " + Values.typeName(target));
        }
    }

    private static void remove(Object target, Object value) {
        if (target instanceof List<?> l) {
            for (int i = 0; i < l.size(); i++) {
                if (Values.equal(l.get(i), value)) {
                    l.remove(i);
                    return;
                }
            }
        } else if (target instanceof Map<?, ?> m) {
            m.remove(value instanceof String ? value : Values.text(value));
        } else if (target instanceof Collection<?> c) {
            c.remove(value);
        } else {
            throw new RuntimeError("Can only remove from a list or record, not from " + Values.typeName(target));
        }
    }

    /** Converts a 1-based position into a 0-based index with a friendly error. */
    private static int position(Object index, int size) {
        long p = Values.toWhole(index, "A position");
        if (p < 1 || p > size) {
            throw new RuntimeError("Position " + p + " is outside the list, which has " + size + " item(s)"
                    + " (positions start at 1)");
        }
        return (int) (p - 1);
    }

    // -------------------------------------------------------------- expressions

    public Object eval(Expr e, Environment env) {
        if (e instanceof Expr.Literal l) {
            return l.value();
        }
        if (e instanceof Expr.Variable v) {
            return env.get(v.name());
        }
        if (e instanceof Expr.Interpolation i) {
            StringBuilder sb = new StringBuilder();
            for (Expr part : i.parts()) {
                sb.append(Values.text(eval(part, env)));
            }
            return sb.toString();
        }
        if (e instanceof Expr.Binary b) {
            return binary(b, env);
        }
        if (e instanceof Expr.Unary u) {
            Object v = eval(u.operand(), env);
            return switch (u.op()) {
                case "neg" -> Values.negate(v);
                case "not" -> !Values.truthy(v, "The value after 'not'");
                case "even" -> Values.toWhole(v, "A number checked for even") % 2 == 0;
                case "odd" -> Values.toWhole(v, "A number checked for odd") % 2 != 0;
                case "empty" -> Values.isEmpty(v);
                default -> throw new IllegalStateException(u.op());
            };
        }
        if (e instanceof Expr.ListLiteral l) {
            List<Object> out = new ArrayList<>();
            for (Expr item : l.items()) {
                out.add(eval(item, env));
            }
            return out;
        }
        if (e instanceof Expr.MapLiteral m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (int k = 0; k < m.keys().size(); k++) {
                out.put(Values.text(eval(m.keys().get(k), env)), eval(m.values().get(k), env));
            }
            return out;
        }
        if (e instanceof Expr.Index ix) {
            return index(eval(ix.target(), env), eval(ix.index(), env));
        }
        if (e instanceof Expr.Member m) {
            return member(eval(m.target(), env), m.name());
        }
        if (e instanceof Expr.Call c) {
            return call(c, env);
        }
        if (e instanceof Expr.New n) {
            Object type = eval(n.type(), env);
            if (!(type instanceof ForeignRef ref)) {
                throw new RuntimeError("'new' needs an imported type (use java \"...\"), not " + Values.typeName(type));
            }
            return ref.construct(evalAll(n.args(), env));
        }
        throw new IllegalStateException("Unknown expression " + e);
    }

    private List<Object> evalAll(List<Expr> exprs, Environment env) {
        List<Object> out = new ArrayList<>(exprs.size());
        for (Expr x : exprs) {
            out.add(eval(x, env));
        }
        return out;
    }

    private Object binary(Expr.Binary b, Environment env) {
        if (b.op().equals("and")) {
            return Values.truthy(eval(b.left(), env), "The left side of 'and'")
                    && Values.truthy(eval(b.right(), env), "The right side of 'and'");
        }
        if (b.op().equals("or")) {
            return Values.truthy(eval(b.left(), env), "The left side of 'or'")
                    || Values.truthy(eval(b.right(), env), "The right side of 'or'");
        }
        Object l = eval(b.left(), env);
        Object r = eval(b.right(), env);
        return switch (b.op()) {
            case "+" -> Values.add(l, r);
            case "-" -> Values.subtract(l, r);
            case "*" -> Values.multiply(l, r);
            case "/" -> Values.divide(l, r);
            case "%" -> Values.modulo(l, r);
            case "concat" -> Values.text(l) + Values.text(r);
            case "==" -> Values.equal(l, r);
            case "!=" -> !Values.equal(l, r);
            case "<" -> Values.compare(l, r) < 0;
            case ">" -> Values.compare(l, r) > 0;
            case "<=" -> Values.compare(l, r) <= 0;
            case ">=" -> Values.compare(l, r) >= 0;
            case "contains" -> Values.contains(l, r);
            default -> throw new IllegalStateException(b.op());
        };
    }

    private static Object index(Object target, Object index) {
        if (target instanceof List<?> l) {
            return l.get(position(index, l.size()));
        }
        if (target instanceof String s) {
            int[] cps = s.codePoints().toArray();
            return new String(cps, position(index, cps.length), 1);
        }
        if (target instanceof Map<?, ?> m) {
            Object key = index instanceof String ? index : Values.text(index);
            if (!m.containsKey(key)) {
                throw new RuntimeError("The record has no entry " + Values.repr(key) + "; it has: " + m.keySet());
            }
            return m.get(key);
        }
        Object asList = JavaBridge.fromJava(target);
        if (asList instanceof List<?> l) {
            return l.get(position(index, l.size()));
        }
        throw new RuntimeError("Cannot take an item of " + Values.typeName(target));
    }

    private Object member(Object target, String name) {
        if (target == null) {
            throw new RuntimeError("Cannot read '" + name + "' of nothing");
        }
        if (target instanceof ForeignRef ref) {
            return ref.member(name);
        }
        if (target instanceof Map<?, ?> m) {
            if (!m.containsKey(name)) {
                throw new RuntimeError("The record has no field '" + name + "'; it has: " + m.keySet());
            }
            return m.get(name);
        }
        requireJavaInterop();
        return JavaBridge.getProperty(target, name);
    }

    private Object call(Expr.Call c, Environment env) {
        if (c.callee() instanceof Expr.Member m) {
            Object target = eval(m.target(), env);
            List<Object> args = evalAll(c.args(), env);
            if (target == null) {
                throw new RuntimeError("Cannot call '" + m.name() + "' on nothing");
            }
            if (target instanceof ForeignRef ref) {
                return ref.invoke(m.name(), args);
            }
            if (target instanceof Map<?, ?> map && map.get(m.name()) instanceof JFlowCallable f) {
                return callFunction(f, args);
            }
            requireJavaInterop();
            return JavaBridge.invokeMethod(target.getClass(), target, m.name(), args);
        }
        Object callee = eval(c.callee(), env);
        List<Object> args = evalAll(c.args(), env);
        if (callee instanceof JFlowCallable f) {
            return callFunction(f, args);
        }
        String what = c.callee() instanceof Expr.Variable v ? "'" + v.name() + "'" : "This value";
        throw new RuntimeError(what + " is " + Values.typeName(callee) + ", not something that can be called");
    }

    private void requireJavaInterop() {
        if (bridges.get("java") == null) {
            throw new RuntimeError("Java host interop is disabled; enable it only for trusted programs");
        }
    }
}
