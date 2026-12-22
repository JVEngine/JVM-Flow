package io.jflow.intent;

import io.jflow.util.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@code <file>.jflow.lock}: the accepted implementation of every intent.
 *
 * <p>Once {@code jflow resolve} has accepted a body (from rules or AI) it is
 * written here, keyed by a hash of the intent's name, parameters, goal and
 * contracts. Builds read the lock and never call a model, so the same source
 * plus the same lock always produces the same program. Commit it next to the
 * source; delete an entry (or run {@code jflow resolve --refresh}) to
 * regenerate it.
 */
public final class LockFile {

    public static final int VERSION = 1;

    /** One accepted implementation. */
    public record Entry(String key, String intent, String goal, String resolver, String source) {
    }

    private final Path path;
    private final Map<String, Entry> entries = new TreeMap<>();

    private LockFile(Path path) {
        this.path = path;
    }

    /** The lock file that belongs to a source file: {@code hello.jflow -> hello.jflow.lock}. */
    public static Path pathFor(Path source) {
        return source.resolveSibling(source.getFileName() + ".lock");
    }

    public static LockFile empty(Path path) {
        return new LockFile(path);
    }

    public static LockFile load(Path path) {
        LockFile lock = new LockFile(path);
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return lock;
        }
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("Refusing to read symbolic-link lock file " + path);
        }
        try {
            String contents;
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                contents = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            Object root = Json.parse(contents);
            if (!(root instanceof Map<?, ?> m) || !(m.get("intents") instanceof List<?> list)) {
                throw new IllegalArgumentException("not a JFlow lock file");
            }
            for (Object o : list) {
                if (o instanceof Map<?, ?> e && e.get("key") instanceof String key && e.get("source") instanceof String src) {
                    lock.entries.put(key, new Entry(key, str(e.get("intent")), str(e.get("goal")),
                            str(e.get("resolver")), src));
                }
            }
            return lock;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + path, e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Broken lock file " + path + ": " + e.getMessage(), e);
        }
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    public Path path() {
        return path;
    }

    public Entry get(String key) {
        return entries.get(key);
    }

    public void put(Entry entry) {
        entries.put(entry.key(), entry);
    }

    /** Keeps only the given keys (removes entries of intents that no longer exist). */
    public boolean retain(java.util.Set<String> keys) {
        return entries.keySet().retainAll(keys);
    }

    public int size() {
        return entries.size();
    }

    public String toJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("jflow_lock_version", (long) VERSION);
        List<Object> list = new ArrayList<>();
        for (Entry e : entries.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", e.key());
            m.put("intent", e.intent());
            m.put("goal", e.goal());
            m.put("resolver", e.resolver());
            m.put("source", e.source());
            list.add(m);
        }
        root.put("intents", list);
        return Json.writePretty(root) + "\n";
    }

    public void save() {
        if (path == null) {
            throw new IllegalStateException("Cannot save a lock file without a path");
        }
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("Refusing to write symbolic-link lock file " + path);
        }
        Path parent = path.toAbsolutePath().getParent();
        Path temp = null;
        try {
            temp = Files.createTempFile(parent, path.getFileName().toString(), ".tmp");
            Files.writeString(temp, toJson(), StandardCharsets.UTF_8, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + path, e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best effort cleanup after a failed write or move.
                }
            }
        }
    }
}
