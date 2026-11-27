package io.jflow.interop;

import io.jflow.runtime.RuntimeError;

import java.util.List;

/** A handle to an imported foreign package or type. */
public interface ForeignRef {

    String displayName();

    /** {@code ref.name}: a constant, field, nested type or function reference. */
    Object member(String name);

    /** {@code ref.name(args)}: call a function / static method. */
    Object invoke(String name, List<Object> args);

    /** {@code new ref with args}. */
    default Object construct(List<Object> args) {
        throw new RuntimeError(displayName() + " cannot be created with 'new'");
    }
}
