package io.jflow.runtime;

import java.util.HashMap;
import java.util.Map;

/**
 * Variable storage. JFlow uses function-level scoping: blocks such as
 * {@code if} and loops share the variables of the enclosing function (or the
 * program). Functions capture the environment they are defined in.
 */
public final class Environment {

    private final Map<String, Object> values = new HashMap<>();
    private final Environment parent;

    public Environment(Environment parent) {
        this.parent = parent;
    }

    public void define(String name, Object value) {
        values.put(name, value);
    }

    /** Assigns the nearest existing variable or defines it locally. */
    public void assign(String name, Object value) {
        for (Environment e = this; e != null; e = e.parent) {
            if (e.values.containsKey(name)) {
                e.values.put(name, value);
                return;
            }
        }
        values.put(name, value);
    }

    public boolean has(String name) {
        for (Environment e = this; e != null; e = e.parent) {
            if (e.values.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    public Object get(String name) {
        for (Environment e = this; e != null; e = e.parent) {
            if (e.values.containsKey(name)) {
                return e.values.get(name);
            }
        }
        throw new RuntimeError("Nothing is known as '" + name + "'");
    }
}
