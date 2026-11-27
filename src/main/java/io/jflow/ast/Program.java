package io.jflow.ast;

import java.util.List;

/** A parsed {@code .jflow} file. */
public record Program(String fileName, String source, List<Stmt> statements) {

    public Program withStatements(List<Stmt> newStatements) {
        return new Program(fileName, source, List.copyOf(newStatements));
    }
}
