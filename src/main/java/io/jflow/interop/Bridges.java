package io.jflow.interop;

import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;

/** Registry of available {@link ForeignBridge}s (built-in plus ServiceLoader plugins). */
public final class Bridges {

    private final Map<String, ForeignBridge> bridges = new TreeMap<>();

    public Bridges() {
        register(new JavaBridge());
        register(new GoBridge());
        for (ForeignBridge b : ServiceLoader.load(ForeignBridge.class)) {
            register(b);
        }
    }

    public void register(ForeignBridge bridge) {
        bridges.put(bridge.language(), bridge);
    }

    public ForeignBridge get(String language) {
        return bridges.get(language);
    }

    public java.util.Set<String> languages() {
        return bridges.keySet();
    }
}
