package io.jflow.lexer;

import java.util.Locale;

/**
 * A lexical token. For {@link TokenType#STRING} the text is the raw, undecoded
 * string body (escapes and {@code {interpolation}} are handled by the parser).
 */
public record Token(TokenType type, String text, int line, int column, int start, int end) {

    /** Case-insensitive comparison for soft keywords. */
    public boolean is(String word) {
        return type == TokenType.WORD && text.equalsIgnoreCase(word);
    }

    public String lower() {
        return text.toLowerCase(Locale.ROOT);
    }

    public String describe() {
        return switch (type) {
            case NEWLINE -> "end of sentence";
            case EOF -> "end of file";
            case STRING -> "text \"" + text + "\"";
            default -> "'" + text + "'";
        };
    }
}
