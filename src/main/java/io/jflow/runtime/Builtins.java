package io.jflow.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The deterministic standard library. Every builtin can be called either as
 * {@code name of x} (one argument) or {@code name(x, y)} / {@code call name
 * with x and y}. Users may shadow builtins with their own definitions.
 */
public final class Builtins {

    private Builtins() {
    }

    record Builtin(String name, int arity, Function<List<Object>, Object> fn) implements JFlowCallable {
        @Override
        public Object call(Interpreter interpreter, List<Object> args) {
            return fn.apply(args);
        }

        @Override
        public String toString() {
            return "builtin " + name;
        }
    }

    private static final Map<String, Builtin> ALL = new LinkedHashMap<>();

    static {
        reg("length", 1, a -> (long) size(a.get(0)));
        reg("size", 1, a -> (long) size(a.get(0)));
        reg("sum", 1, a -> {
            Object total = 0L;
            for (Object o : items(a.get(0), "sum")) {
                total = Values.add(total, o);
            }
            return total;
        });
        reg("maximum", -1, a -> extreme(a, 1));
        reg("max", -1, a -> extreme(a, 1));
        reg("minimum", -1, a -> extreme(a, -1));
        reg("min", -1, a -> extreme(a, -1));
        reg("average", 1, a -> {
            List<Object> xs = items(a.get(0), "average");
            if (xs.isEmpty()) {
                throw new RuntimeError("Cannot take the average of an empty list");
            }
            Object total = 0L;
            for (Object o : xs) {
                total = Values.add(total, o);
            }
            return ((Number) total).doubleValue() / xs.size();
        });
        reg("uppercase", 1, a -> Values.text(a.get(0)).toUpperCase(Locale.ROOT));
        reg("lowercase", 1, a -> Values.text(a.get(0)).toLowerCase(Locale.ROOT));
        reg("trim", 1, a -> Values.text(a.get(0)).strip());
        reg("text", 1, a -> Values.text(a.get(0)));
        reg("number", 1, a -> toNumber(a.get(0)));
        reg("round", 1, a -> Math.round(num(a.get(0)).doubleValue()));
        reg("floor", 1, a -> (long) Math.floor(num(a.get(0)).doubleValue()));
        reg("ceiling", 1, a -> (long) Math.ceil(num(a.get(0)).doubleValue()));
        reg("abs", 1, a -> Values.isWhole(a.get(0)) ? (Object) Math.abs(num(a.get(0)).longValue())
                : (Object) Math.abs(num(a.get(0)).doubleValue()));
        reg("sqrt", 1, a -> Math.sqrt(num(a.get(0)).doubleValue()));
        reg("power", 2, a -> {
            if (Values.isWhole(a.get(0)) && Values.isWhole(a.get(1)) && num(a.get(1)).longValue() >= 0) {
                long base = num(a.get(0)).longValue();
                long result = 1;
                for (long i = 0; i < num(a.get(1)).longValue(); i++) {
                    result = (Long) Values.multiply(result, base);
                }
                return result;
            }
            return Math.pow(num(a.get(0)).doubleValue(), num(a.get(1)).doubleValue());
        });
        reg("range", 2, a -> {
            long from = Values.toWhole(a.get(0), "The start of a range");
            long to = Values.toWhole(a.get(1), "The end of a range");
            List<Object> out = new ArrayList<>();
            for (long i = from; i <= to; i++) {
                out.add(i);
            }
            return out;
        });
        reg("sorted", 1, a -> {
            List<Object> out = new ArrayList<>(items(a.get(0), "sort"));
            out.sort(Values::compare);
            return out;
        });
        reg("reversed", 1, a -> {
            if (a.get(0) instanceof String s) {
                return new StringBuilder(s).reverse().toString();
            }
            List<Object> out = new ArrayList<>(items(a.get(0), "reverse"));
            Collections.reverse(out);
            return out;
        });
        reg("keys", 1, a -> new ArrayList<Object>(map(a.get(0)).keySet()));
        reg("values", 1, a -> new ArrayList<Object>(map(a.get(0)).values()));
        reg("split", 2, a -> {
            List<Object> out = new ArrayList<>();
            String sep = Values.text(a.get(1));
            String s = Values.text(a.get(0));
            if (sep.isEmpty()) {
                s.codePoints().forEach(cp -> out.add(new String(Character.toChars(cp))));
                return out;
            }
            int start = 0;
            int idx;
            while ((idx = s.indexOf(sep, start)) >= 0) {
                out.add(s.substring(start, idx));
                start = idx + sep.length();
            }
            out.add(s.substring(start));
            return out;
        });
        reg("join", 2, a -> {
            StringBuilder sb = new StringBuilder();
            String sep = Values.text(a.get(1));
            List<Object> xs = items(a.get(0), "join");
            for (int i = 0; i < xs.size(); i++) {
                if (i > 0) {
                    sb.append(sep);
                }
                sb.append(Values.text(xs.get(i)));
            }
            return sb.toString();
        });
        reg("first", 1, a -> {
            List<Object> xs = items(a.get(0), "take the first item of");
            if (xs.isEmpty()) {
                throw new RuntimeError("The list is empty, so it has no first item");
            }
            return xs.get(0);
        });
        reg("last", 1, a -> {
            List<Object> xs = items(a.get(0), "take the last item of");
            if (xs.isEmpty()) {
                throw new RuntimeError("The list is empty, so it has no last item");
            }
            return xs.get(xs.size() - 1);
        });
        reg("type", 1, a -> Values.typeName(a.get(0)));
        reg("copy", 1, a -> {
            Object v = a.get(0);
            if (v instanceof Map<?, ?> m) {
                return new LinkedHashMap<Object, Object>(m);
            }
            return new ArrayList<>(items(v, "copy"));
        });
    }

    private static void reg(String name, int arity, Function<List<Object>, Object> fn) {
        ALL.put(name, new Builtin(name, arity, fn));
    }

    public static Map<String, ? extends JFlowCallable> all() {
        return Collections.unmodifiableMap(ALL);
    }

    public static boolean isBuiltin(String name) {
        return ALL.containsKey(name);
    }

    private static Number num(Object v) {
        if (v instanceof Number n) {
            return n;
        }
        throw new RuntimeError("Expected a number but got " + Values.typeName(v) + " " + Values.repr(v));
    }

    private static Object toNumber(Object v) {
        if (v instanceof Number) {
            return v;
        }
        String s = Values.text(v).strip();
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException e2) {
                throw new RuntimeError("\"" + s + "\" is not a number");
            }
        }
    }

    private static int size(Object v) {
        if (v instanceof String s) {
            return s.codePointCount(0, s.length());
        }
        if (v instanceof Collection<?> c) {
            return c.size();
        }
        if (v instanceof Map<?, ?> m) {
            return m.size();
        }
        throw new RuntimeError("Cannot measure the length of " + Values.typeName(v) + " " + Values.repr(v));
    }

    @SuppressWarnings("unchecked")
    static List<Object> items(Object v, String verb) {
        if (v instanceof List<?> l) {
            return (List<Object>) l;
        }
        if (v instanceof Collection<?> c) {
            return new ArrayList<>(c);
        }
        if (v instanceof Map<?, ?> m) {
            return new ArrayList<>(m.keySet());
        }
        throw new RuntimeError("Cannot " + verb + " " + Values.typeName(v) + " " + Values.repr(v)
                + "; a list is needed");
    }

    private static Map<?, ?> map(Object v) {
        if (v instanceof Map<?, ?> m) {
            return m;
        }
        throw new RuntimeError("Expected a record but got " + Values.typeName(v) + " " + Values.repr(v));
    }

    private static Object extreme(List<Object> args, int sign) {
        List<Object> xs = args.size() == 1 ? items(args.get(0), "find the extreme of") : args;
        if (xs.isEmpty()) {
            throw new RuntimeError("Cannot find the " + (sign > 0 ? "maximum" : "minimum") + " of an empty list");
        }
        Object best = xs.get(0);
        for (Object o : xs) {
            if (Values.compare(o, best) * sign > 0) {
                best = o;
            }
        }
        return best;
    }
}
