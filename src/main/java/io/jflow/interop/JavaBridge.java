package io.jflow.interop;

import io.jflow.runtime.Interpreter;
import io.jflow.runtime.JFlowCallable;
import io.jflow.runtime.RuntimeError;
import io.jflow.runtime.Values;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Imports any public Java class: {@code use java "java.time.LocalDate"}.
 *
 * <p>Overloads are resolved deterministically: every applicable candidate gets
 * a conversion cost, the cheapest wins, and ties are broken by the method
 * signature's text so the same program always calls the same member.
 * Members are invoked through {@link MethodHandles#publicLookup()} using a
 * public, exported owner type, so only public API is reachable.
 */
public final class JavaBridge implements ForeignBridge {

    @Override
    public String language() {
        return "java";
    }

    @Override
    public ForeignRef load(String path) {
        try {
            Class<?> c = Class.forName(path, true, Thread.currentThread().getContextClassLoader());
            if (!isAccessible(c)) {
                throw new RuntimeError("Java class '" + path + "' is not public API");
            }
            return new ClassRef(c);
        } catch (ClassNotFoundException e) {
            throw new RuntimeError("Java class '" + path + "' was not found on the classpath"
                    + " (use the full name, e.g. \"java.util.ArrayList\")");
        }
    }

    /** A handle to a Java class: static members and constructors. */
    public static final class ClassRef implements ForeignRef {
        private final Class<?> type;

        ClassRef(Class<?> type) {
            this.type = type;
        }

        public Class<?> type() {
            return type;
        }

        @Override
        public String displayName() {
            return "Java class " + type.getName();
        }

        @Override
        public Object member(String name) {
            try {
                Field f = type.getField(name);
                if (Modifier.isStatic(f.getModifiers())) {
                    return Values.normalize(f.get(null));
                }
            } catch (NoSuchFieldException | IllegalAccessException ignored) {
                // fall through
            }
            for (Class<?> nested : type.getClasses()) {
                if (nested.getSimpleName().equals(name)) {
                    return new ClassRef(nested);
                }
            }
            boolean hasStatic = false;
            for (Method m : type.getMethods()) {
                if (m.getName().equals(name) && Modifier.isStatic(m.getModifiers())) {
                    hasStatic = true;
                    break;
                }
            }
            if (hasStatic) {
                return new MethodRef(this, name);
            }
            throw new RuntimeError(displayName() + " has no public static member '" + name + "'");
        }

        @Override
        public Object invoke(String name, List<Object> args) {
            return invokeMethod(type, null, name, args);
        }

        @Override
        public Object construct(List<Object> args) {
            List<Candidate> candidates = new ArrayList<>();
            if (!Modifier.isAbstract(type.getModifiers()) && !type.isInterface()) {
                for (Constructor<?> c : type.getConstructors()) {
                    candidates.add(new Candidate(type, c));
                }
            }
            Candidate best = choose(candidates, args, "constructor of " + type.getName());
            try {
                MethodHandle mh = MethodHandles.publicLookup().findConstructor(type,
                        MethodType.methodType(void.class, best.executable.getParameterTypes()));
                return Values.normalize(mh.asFixedArity().invokeWithArguments(convertAll(best.executable, args)));
            } catch (RuntimeError e) {
                throw e;
            } catch (Throwable t) {
                throw wrap(type.getSimpleName(), t);
            }
        }

        @Override
        public String toString() {
            return type.getName();
        }
    }

    /** A static method used as a value: {@code let biggest be Math.max}. */
    record MethodRef(ClassRef owner, String method) implements JFlowCallable {
        @Override
        public String name() {
            return owner.type().getSimpleName() + "." + method;
        }

        @Override
        public int arity() {
            return -1;
        }

        @Override
        public Object call(Interpreter interpreter, List<Object> args) {
            return owner.invoke(method, args);
        }
    }

    // ---------------------------------------------------------------- instances

    /** {@code obj.name}: public field, then {@code name()}, {@code getName()}, {@code isName()}. */
    public static Object getProperty(Object target, String name) {
        Class<?> c = target.getClass();
        for (Class<?> t : publicTypes(c)) {
            try {
                Field f = t.getField(name);
                if (!Modifier.isStatic(f.getModifiers())) {
                    return Values.normalize(f.get(target));
                }
            } catch (NoSuchFieldException | IllegalAccessException ignored) {
                // try the next type
            }
        }
        String cap = name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (String candidate : List.of(name, "get" + cap, "is" + cap)) {
            if (!findMethods(c, candidate, false, 0).isEmpty()) {
                return invokeMethod(c, target, candidate, List.of());
            }
        }
        throw new RuntimeError(Values.typeName(target) + " has no property '" + name + "'");
    }

    /** {@code obj.name(args)} (instance) or {@code Type.name(args)} (when target is null). */
    public static Object invokeMethod(Class<?> type, Object target, String name, List<Object> args) {
        boolean isStatic = target == null;
        List<Candidate> candidates = findMethods(type, name, isStatic, -1);
        String what = (isStatic ? type.getSimpleName() + "." : Values.typeName(target) + ".") + name;
        if (candidates.isEmpty()) {
            throw new RuntimeError(what + " does not exist (no public " + (isStatic ? "static " : "")
                    + "method named '" + name + "')");
        }
        Candidate best = choose(candidates, args, what);
        Method m = (Method) best.executable;
        try {
            MethodType mt = MethodType.methodType(m.getReturnType(), m.getParameterTypes());
            MethodHandle mh = isStatic
                    ? MethodHandles.publicLookup().findStatic(best.owner, name, mt)
                    : MethodHandles.publicLookup().findVirtual(best.owner, name, mt);
            List<Object> callArgs = new ArrayList<>();
            if (!isStatic) {
                callArgs.add(target);
            }
            callArgs.addAll(convertAll(m, args));
            Object result = mh.asFixedArity().invokeWithArguments(callArgs);
            return fromJava(result);
        } catch (RuntimeError e) {
            throw e;
        } catch (Throwable t) {
            throw wrap(what, t);
        }
    }

    private static RuntimeError wrap(String what, Throwable t) {
        String msg = t.getMessage() == null ? t.getClass().getSimpleName()
                : t.getClass().getSimpleName() + ": " + t.getMessage();
        return new RuntimeError(what + " failed: " + msg, t);
    }

    // --------------------------------------------------------------- resolution

    private record Candidate(Class<?> owner, Executable executable) {
    }

    private static boolean isAccessible(Class<?> c) {
        return Modifier.isPublic(c.getModifiers()) && c.getModule().isExported(c.getPackageName());
    }

    /** The class and all its supertypes that are public and exported, most specific first. */
    private static List<Class<?>> publicTypes(Class<?> c) {
        Set<Class<?>> seen = new LinkedHashSet<>();
        Deque<Class<?>> queue = new ArrayDeque<>();
        queue.add(c);
        List<Class<?>> out = new ArrayList<>();
        while (!queue.isEmpty()) {
            Class<?> t = queue.poll();
            if (t == null || !seen.add(t)) {
                continue;
            }
            if (isAccessible(t)) {
                out.add(t);
            }
            if (t.getSuperclass() != null) {
                queue.add(t.getSuperclass());
            }
            queue.addAll(List.of(t.getInterfaces()));
        }
        if (c.isInterface()) {
            out.add(Object.class);
        }
        return out;
    }

    private static List<Candidate> findMethods(Class<?> c, String name, boolean isStatic, int arity) {
        Map<String, Candidate> bySignature = new LinkedHashMap<>();
        for (Class<?> t : isStatic ? List.<Class<?>>of(c) : publicTypes(c)) {
            for (Method m : t.getMethods()) {
                if (!m.getName().equals(name) || Modifier.isStatic(m.getModifiers()) != isStatic) {
                    continue;
                }
                if (arity >= 0 && m.getParameterCount() != arity) {
                    continue;
                }
                String sig = signature(m);
                bySignature.putIfAbsent(sig, new Candidate(t, m));
            }
        }
        return new ArrayList<>(bySignature.values());
    }

    private static String signature(Executable e) {
        StringBuilder sb = new StringBuilder(e.getName()).append('(');
        for (Class<?> p : e.getParameterTypes()) {
            sb.append(p.getTypeName()).append(',');
        }
        return sb.append(')').toString();
    }

    private static Candidate choose(List<Candidate> candidates, List<Object> args, String what) {
        Candidate best = null;
        int bestCost = Integer.MAX_VALUE;
        List<Candidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparing(c -> signature(c.executable)));
        for (Candidate c : sorted) {
            int cost = cost(c.executable, args);
            if (cost >= 0 && cost < bestCost) {
                best = c;
                bestCost = cost;
            }
        }
        if (best == null) {
            StringBuilder sb = new StringBuilder();
            for (Candidate c : sorted) {
                sb.append("\n    ").append(c.executable.toGenericString());
            }
            throw new RuntimeError("No version of " + what + " accepts " + describeArgs(args)
                    + (sorted.isEmpty() ? "" : "; available:" + sb));
        }
        return best;
    }

    private static String describeArgs(List<Object> args) {
        if (args.isEmpty()) {
            return "no arguments";
        }
        List<String> parts = new ArrayList<>();
        for (Object a : args) {
            parts.add(Values.typeName(a));
        }
        return "(" + String.join(", ", parts) + ")";
    }

    private static int cost(Executable e, List<Object> args) {
        Class<?>[] params = e.getParameterTypes();
        int n = params.length;
        if (e.isVarArgs()) {
            if (args.size() == n && cost(params[n - 1], args.get(n - 1)) >= 0) {
                return fixedCost(params, args, n);
            }
            if (args.size() < n - 1) {
                return -1;
            }
            int total = fixedCost(params, args, n - 1);
            if (total < 0) {
                return -1;
            }
            Class<?> component = params[n - 1].getComponentType();
            for (int i = n - 1; i < args.size(); i++) {
                int c = cost(component, args.get(i));
                if (c < 0) {
                    return -1;
                }
                total += c;
            }
            return total + 10;
        }
        if (args.size() != n) {
            return -1;
        }
        return fixedCost(params, args, n);
    }

    private static int fixedCost(Class<?>[] params, List<Object> args, int count) {
        int total = 0;
        for (int i = 0; i < count; i++) {
            int c = cost(params[i], args.get(i));
            if (c < 0) {
                return -1;
            }
            total += c;
        }
        return total;
    }

    private static Class<?> box(Class<?> p) {
        if (!p.isPrimitive()) {
            return p;
        }
        return MethodType.methodType(p).wrap().returnType();
    }

    private static int cost(Class<?> p, Object a) {
        if (a == null) {
            return p.isPrimitive() ? -1 : 1;
        }
        Class<?> b = box(p);
        if (a instanceof Long l) {
            if (b == Long.class) {
                return 0;
            }
            if (b == Integer.class) {
                return l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE ? 1 : -1;
            }
            if (b == Short.class) {
                return l >= Short.MIN_VALUE && l <= Short.MAX_VALUE ? 3 : -1;
            }
            if (b == Byte.class) {
                return l >= Byte.MIN_VALUE && l <= Byte.MAX_VALUE ? 3 : -1;
            }
            if (b == Double.class) {
                return 2;
            }
            if (b == Float.class) {
                return 4;
            }
            if (b == java.math.BigInteger.class || b == java.math.BigDecimal.class) {
                return 4;
            }
        }
        if (a instanceof Double) {
            if (b == Double.class) {
                return 0;
            }
            if (b == Float.class) {
                return 2;
            }
            if (b == java.math.BigDecimal.class) {
                return 4;
            }
        }
        if (a instanceof String s && s.length() == 1 && b == Character.class) {
            return 3;
        }
        if (p.isArray() && a instanceof Collection<?> col) {
            for (Object o : col) {
                if (cost(p.getComponentType(), o) < 0) {
                    return -1;
                }
            }
            return 5;
        }
        if (b.isInstance(a)) {
            if (a.getClass() == b) {
                return 0;
            }
            return b == Object.class ? 6 : 2;
        }
        return -1;
    }

    private static List<Object> convertAll(Executable e, List<Object> args) {
        Class<?>[] params = e.getParameterTypes();
        int n = params.length;
        List<Object> out = new ArrayList<>();
        boolean packVarargs = e.isVarArgs()
                && !(args.size() == n && cost(params[n - 1], args.get(n - 1)) >= 0);
        int fixed = packVarargs ? n - 1 : n;
        for (int i = 0; i < fixed; i++) {
            out.add(convert(params[i], args.get(i)));
        }
        if (packVarargs) {
            Class<?> component = params[n - 1].getComponentType();
            Object array = Array.newInstance(component, args.size() - fixed);
            for (int i = fixed; i < args.size(); i++) {
                Array.set(array, i - fixed, convert(component, args.get(i)));
            }
            out.add(array);
        }
        return out;
    }

    private static Object convert(Class<?> p, Object a) {
        if (a == null) {
            return null;
        }
        Class<?> b = box(p);
        if (a instanceof Long l) {
            if (b == Integer.class) {
                return l.intValue();
            }
            if (b == Short.class) {
                return l.shortValue();
            }
            if (b == Byte.class) {
                return l.byteValue();
            }
            if (b == Double.class) {
                return l.doubleValue();
            }
            if (b == Float.class) {
                return l.floatValue();
            }
            if (b == java.math.BigInteger.class) {
                return java.math.BigInteger.valueOf(l);
            }
            if (b == java.math.BigDecimal.class) {
                return java.math.BigDecimal.valueOf(l);
            }
        }
        if (a instanceof Double d) {
            if (b == Float.class) {
                return d.floatValue();
            }
            if (b == java.math.BigDecimal.class) {
                return java.math.BigDecimal.valueOf(d);
            }
        }
        if (a instanceof String s && b == Character.class) {
            return s.charAt(0);
        }
        if (p.isArray() && a instanceof Collection<?> col) {
            Object array = Array.newInstance(p.getComponentType(), col.size());
            int i = 0;
            for (Object o : col) {
                Array.set(array, i++, convert(p.getComponentType(), o));
            }
            return array;
        }
        return a;
    }

    /** Converts Java results to JFlow values (boxed primitives widened, arrays to lists). */
    public static Object fromJava(Object v) {
        if (v != null && v.getClass().isArray()) {
            List<Object> out = new ArrayList<>();
            int len = Array.getLength(v);
            for (int i = 0; i < len; i++) {
                out.add(fromJava(Array.get(v, i)));
            }
            return out;
        }
        return Values.normalize(v);
    }
}
