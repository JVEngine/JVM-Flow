package io.jflow.ast;

import java.util.List;

/** Expressions of the JFlow Logic IR. Every node remembers its source line. */
public sealed interface Expr {

    int line();

    /** A number ({@link Long} or {@link Double}), text, boolean or {@code nothing}. */
    record Literal(Object value, int line) implements Expr {
    }

    record Variable(String name, int line) implements Expr {
    }

    /** Text with {@code {expression}} placeholders, rendered left to right. */
    record Interpolation(List<Expr> parts, int line) implements Expr {
    }

    /**
     * A binary operation. Operators are normalised regardless of whether the
     * source used English ({@code plus}) or symbols ({@code +}): {@code + - * / %
     * == != < > <= >= and or concat contains}.
     */
    record Binary(String op, Expr left, Expr right, int line) implements Expr {
    }

    /** A unary operation: {@code neg not even odd empty}. */
    record Unary(String op, Expr operand, int line) implements Expr {
    }

    record ListLiteral(List<Expr> items, int line) implements Expr {
    }

    record MapLiteral(List<Expr> keys, List<Expr> values, int line) implements Expr {
    }

    /** {@code item N of X}: 1-based list position, text position or map key. */
    record Index(Expr target, Expr index, int line) implements Expr {
    }

    /** {@code target.name}: map entry, foreign member or Java property. */
    record Member(Expr target, String name, int line) implements Expr {
    }

    /** A call. When {@code callee} is a {@link Member} this is a method call. */
    record Call(Expr callee, List<Expr> args, int line) implements Expr {
    }

    /** {@code new Type with a and b}: construct a foreign (e.g. Java) object. */
    record New(Expr type, List<Expr> args, int line) implements Expr {
    }
}
