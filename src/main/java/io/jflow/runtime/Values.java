package io.jflow.runtime;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Deterministic value semantics shared by the interpreter and the builtins.
 *
 * <p>Whole numbers are {@link Long}, decimals are {@link Double}. Integer
 * arithmetic is exact and overflow is an error rather than silently wrapping.
 * Division of whole numbers yields a whole number when exact and a decimal
 * otherwise ({@code 7 divided by 2} is {@code 3.5}).
 */
public final class Values {

    private Values() {
    }

    public static String typeName(Object v) {
        if (v == null) {
            return "nothing";
        }
        if (v instanceof Long || v instanceof Integer) {
            return "whole number";
        }
        if (v instanceof Number) {
            return "number";
        }
        if (v instanceof String) {
            return "text";
        }
        if (v instanceof Boolean) {
            return "yes/no";
        }
        if (v instanceof List) {
            return "list";
        }
        if (v instanceof Map) {
            return "record";
        }
        if (v instanceof JFlowCallable) {
            return "function";
        }
        return v.getClass().getName();
    }

    /** Converts results from foreign code into JFlow's canonical value types. */
    public static Object normalize(Object v) {
        if (v instanceof Integer || v instanceof Short || v instanceof Byte) {
            return ((Number) v).longValue();
        }
        if (v instanceof Float f) {
            return f.doubleValue();
        }
        if (v instanceof Character c) {
            return c.toString();
        }
        return v;
    }

    public static String text(Object v) {
        if (v == null) {
            return "nothing";
        }
        if (v instanceof Double d) {
            return formatDouble(d);
        }
        if (v instanceof List<?> list) {
            return list.stream().map(Values::repr).collect(Collectors.joining(", ", "[", "]"));
        }
        if (v instanceof Map<?, ?> map) {
            return map.entrySet().stream()
                    .map(e -> e.getKey() + ": " + repr(e.getValue()))
                    .collect(Collectors.joining(", ", "{", "}"));
        }
        if (v instanceof Object[] arr) {
            return text(List.of(arr));
        }
        return String.valueOf(normalize(v));
    }

    /** Like {@link #text} but quotes text values, used inside lists/records. */
    public static String repr(Object v) {
        if (v instanceof String s) {
            return "\"" + s + "\"";
        }
        return text(v);
    }

    private static String formatDouble(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            return Double.toString(d);
        }
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) d);
        }
        return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
    }

    public static boolean isNumber(Object v) {
        return v instanceof Number;
    }

    public static boolean isWhole(Object v) {
        return v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte;
    }

    public static boolean truthy(Object v, String what) {
        if (v instanceof Boolean b) {
            return b;
        }
        throw new RuntimeError(what + " must be yes/no (true/false), but it is " + typeName(v) + " " + repr(v));
    }

    public static Object add(Object a, Object b) {
        if (a instanceof String || b instanceof String) {
            return text(a) + text(b);
        }
        if (a instanceof List<?> la && b instanceof List<?> lb) {
            java.util.List<Object> out = new java.util.ArrayList<>(la);
            out.addAll(lb);
            return out;
        }
        requireNumbers("add", a, b);
        if (isWhole(a) && isWhole(b)) {
            return exact(() -> Math.addExact(((Number) a).longValue(), ((Number) b).longValue()));
        }
        return ((Number) a).doubleValue() + ((Number) b).doubleValue();
    }

    public static Object subtract(Object a, Object b) {
        requireNumbers("subtract", a, b);
        if (isWhole(a) && isWhole(b)) {
            return exact(() -> Math.subtractExact(((Number) a).longValue(), ((Number) b).longValue()));
        }
        return ((Number) a).doubleValue() - ((Number) b).doubleValue();
    }

    public static Object multiply(Object a, Object b) {
        if (a instanceof String s && isWhole(b)) {
            return s.repeat((int) ((Number) b).longValue());
        }
        requireNumbers("multiply", a, b);
        if (isWhole(a) && isWhole(b)) {
            return exact(() -> Math.multiplyExact(((Number) a).longValue(), ((Number) b).longValue()));
        }
        return ((Number) a).doubleValue() * ((Number) b).doubleValue();
    }

    public static Object divide(Object a, Object b) {
        requireNumbers("divide", a, b);
        if (((Number) b).doubleValue() == 0) {
            throw new RuntimeError("Cannot divide " + text(a) + " by zero");
        }
        if (isWhole(a) && isWhole(b)) {
            long x = ((Number) a).longValue();
            long y = ((Number) b).longValue();
            if (x % y == 0) {
                return x / y;
            }
        }
        return ((Number) a).doubleValue() / ((Number) b).doubleValue();
    }

    public static Object modulo(Object a, Object b) {
        requireNumbers("take the remainder of", a, b);
        if (((Number) b).doubleValue() == 0) {
            throw new RuntimeError("Cannot take the remainder of " + text(a) + " divided by zero");
        }
        if (isWhole(a) && isWhole(b)) {
            return Math.floorMod(((Number) a).longValue(), ((Number) b).longValue());
        }
        return ((Number) a).doubleValue() % ((Number) b).doubleValue();
    }

    public static Object negate(Object a) {
        if (isWhole(a)) {
            return exact(() -> Math.negateExact(((Number) a).longValue()));
        }
        if (a instanceof Number n) {
            return -n.doubleValue();
        }
        throw new RuntimeError("Cannot make " + typeName(a) + " " + repr(a) + " negative");
    }

    private static Object exact(java.util.function.LongSupplier op) {
        try {
            return op.getAsLong();
        } catch (ArithmeticException e) {
            throw new RuntimeError("The whole number is too large (overflow); use decimals for huge values");
        }
    }

    private static void requireNumbers(String verb, Object a, Object b) {
        if (!(a instanceof Number) || !(b instanceof Number)) {
            throw new RuntimeError("Cannot " + verb + " " + typeName(a) + " " + repr(a) + " and "
                    + typeName(b) + " " + repr(b));
        }
    }

    public static boolean equal(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            if (isWhole(x) && isWhole(y)) {
                return x.longValue() == y.longValue();
            }
            return x.doubleValue() == y.doubleValue();
        }
        if (a instanceof List<?> la && b instanceof List<?> lb) {
            if (la.size() != lb.size()) {
                return false;
            }
            for (int i = 0; i < la.size(); i++) {
                if (!equal(la.get(i), lb.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(a, b);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int compare(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            if (isWhole(x) && isWhole(y)) {
                return Long.compare(x.longValue(), y.longValue());
            }
            return Double.compare(x.doubleValue(), y.doubleValue());
        }
        if (a instanceof String x && b instanceof String y) {
            return x.compareTo(y);
        }
        if (a != null && b != null && a.getClass() == b.getClass() && a instanceof Comparable c) {
            return c.compareTo(b);
        }
        throw new RuntimeError("Cannot compare " + typeName(a) + " " + repr(a) + " with "
                + typeName(b) + " " + repr(b));
    }

    public static boolean contains(Object container, Object item) {
        if (container instanceof String s) {
            return s.contains(text(item));
        }
        if (container instanceof Map<?, ?> m) {
            return m.containsKey(item instanceof String ? item : text(item));
        }
        if (container instanceof Collection<?> c) {
            for (Object o : c) {
                if (equal(o, item)) {
                    return true;
                }
            }
            return false;
        }
        throw new RuntimeError("Cannot look inside " + typeName(container) + " " + repr(container));
    }

    public static long toWhole(Object v, String what) {
        if (isWhole(v)) {
            return ((Number) v).longValue();
        }
        if (v instanceof Double d && d == Math.rint(d)) {
            return d.longValue();
        }
        throw new RuntimeError(what + " must be a whole number, but it is " + typeName(v) + " " + repr(v));
    }

    public static boolean isEmpty(Object v) {
        if (v == null) {
            return true;
        }
        if (v instanceof String s) {
            return s.isEmpty();
        }
        if (v instanceof Collection<?> c) {
            return c.isEmpty();
        }
        if (v instanceof Map<?, ?> m) {
            return m.isEmpty();
        }
        throw new RuntimeError("Cannot check whether " + typeName(v) + " " + repr(v) + " is empty");
    }
}
