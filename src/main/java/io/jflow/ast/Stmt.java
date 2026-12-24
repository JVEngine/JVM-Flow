package io.jflow.ast;

import java.util.List;

/** Statements ("sentences") of the JFlow Logic IR. */
public sealed interface Stmt {

    int line();

    /** {@code let x be ...}: declare in the current scope. */
    record Let(String name, Expr value, int line) implements Stmt {
    }

    /** {@code set x to ...}: assign the nearest existing variable or declare it. */
    record Set(String name, Expr value, int line) implements Stmt {
    }

    /** {@code set item K of X to V}. */
    record SetItem(Expr target, Expr index, Expr value, int line) implements Stmt {
    }

    /** {@code increase x by n} / {@code decrease x by n}. */
    record Change(String name, Expr amount, boolean increase, int line) implements Stmt {
    }

    record Say(List<Expr> values, int line) implements Stmt {
    }

    /** {@code ask "prompt" into name}: read a line of input. */
    record Ask(Expr prompt, String name, int line) implements Stmt {
    }

    record If(Expr condition, List<Stmt> then, List<Stmt> otherwise, int line) implements Stmt {
    }

    record RepeatTimes(Expr count, List<Stmt> body, int line) implements Stmt {
    }

    /** {@code while c} / {@code repeat while c} / {@code repeat until c} (until = negated). */
    record While(Expr condition, boolean until, List<Stmt> body, int line) implements Stmt {
    }

    record ForEach(String variable, Expr iterable, List<Stmt> body, int line) implements Stmt {
    }

    /** {@code count i from a to b [by s]}: inclusive numeric loop. */
    record CountLoop(String variable, Expr from, Expr to, Expr step, List<Stmt> body, int line) implements Stmt {
    }

    record Stop(int line) implements Stmt {
    }

    record Skip(int line) implements Stmt {
    }

    record FunctionDef(String name, List<String> params, List<Stmt> body, int line) implements Stmt {
    }

    record Return(Expr value, int line) implements Stmt {
    }

    record AddTo(Expr value, Expr target, int line) implements Stmt {
    }

    record RemoveFrom(Expr value, Expr target, int line) implements Stmt {
    }

    record ExprStmt(Expr expr, int line) implements Stmt {
    }

    /** {@code use java "java.util.ArrayList" as List}: import through a foreign bridge. */
    record Use(String language, String path, String alias, int line) implements Stmt {
    }

    /** {@code require c} / {@code ensure c}; {@code text} is the original wording. */
    record Contract(Expr condition, Expr message, String text, boolean ensure, int line) implements Stmt {
    }

    /** {@code attempt ... on failure as e ... end}. */
    record Attempt(List<Stmt> body, String errorName, List<Stmt> handler, int line) implements Stmt {
    }

    record Fail(Expr message, int line) implements Stmt {
    }

    /** A top-level behavior example, executed only by the examples command. */
    record Example(String intent, List<Expr> args, Expr expected, int line) implements Stmt {
    }

    /**
     * An intent declaration: a human goal plus optional contracts and an
     * optional implementation. A named intent behaves like a function; an
     * anonymous one runs in place. An intent with an empty {@code body} is
     * <em>unresolved</em> and must be completed by an
     * {@link io.jflow.intent.IntentResolver} (lockfile, rules or AI).
     */
    record Intent(String name, List<String> params, String goal, List<Contract> requires,
                  List<Contract> ensures, List<Stmt> body, int line) implements Stmt {

        public boolean isResolved() {
            return !body.isEmpty();
        }

        public String displayName() {
            return name != null ? name : "\"" + goal + "\"";
        }

        public Intent withBody(List<Stmt> newBody) {
            return new Intent(name, params, goal, requires, ensures, List.copyOf(newBody), line);
        }
    }
}
