package io.jflow.interop;

/**
 * Service-provider interface for importing code from another ecosystem with
 * {@code use <language> "<path>" [as alias]}.
 *
 * <p>JFlow ships with {@code java} and {@code go} bridges. Additional bridges
 * (Kotlin, Python, WASM, ...) can be added without touching the compiler by
 * implementing this interface and registering it in
 * {@code META-INF/services/io.jflow.interop.ForeignBridge}.
 *
 * <p>Bridges must be <em>deterministic</em>: the same import and the same
 * arguments always select the same foreign member.
 */
public interface ForeignBridge {

    /** The word used after {@code use}, e.g. {@code java}. */
    String language();

    /** Loads a package/class/module and returns the value bound to its alias. */
    ForeignRef load(String path);

    /** The name bound when no {@code as alias} is given. */
    default String defaultAlias(String path) {
        return lastSegment(path);
    }

    /** The last segment of a dotted or slashed path: {@code java.util.ArrayList -> ArrayList}. */
    static String lastSegment(String path) {
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int cut = Math.max(Math.max(p.lastIndexOf('.'), p.lastIndexOf('/')), p.lastIndexOf('$'));
        return p.substring(cut + 1);
    }
}
