package io.jflow.runtime;

import java.util.List;

/** Anything that can be called from JFlow: user functions, intents, builtins, foreign functions. */
public interface JFlowCallable {

    String name();

    /** Number of expected arguments, or {@code -1} when variable. */
    int arity();

    Object call(Interpreter interpreter, List<Object> args);
}
