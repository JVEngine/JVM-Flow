package io.jflow.lexer;

import io.jflow.diag.JFlowException;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts {@code .jflow} source text into tokens.
 *
 * <p>JFlow is sentence oriented: a newline ends a sentence, and so does a
 * period that is followed by whitespace or the end of the file
 * ({@code say "hi".}). A period directly followed by a letter is member access
 * ({@code Math.max}). Newlines inside brackets are ignored so long lists can
 * span several lines. Comments start with {@code #} or {@code //}.
 */
public final class Lexer {

    private final String src;
    private final List<Token> tokens = new ArrayList<>();
    private int pos;
    private int line = 1;
    private int lineStart;
    private int nesting;

    public Lexer(String src) {
        this.src = src;
    }

    public static List<Token> tokenize(String src) {
        return new Lexer(src).run();
    }

    public List<Token> run() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\f') {
                pos++;
            } else if (c == '\n') {
                if (nesting == 0) {
                    add(TokenType.NEWLINE, "\n", pos, pos + 1);
                }
                pos++;
                line++;
                lineStart = pos;
            } else if (c == '#' || (c == '/' && peek(1) == '/')) {
                while (pos < src.length() && src.charAt(pos) != '\n') {
                    pos++;
                }
            } else if (c == '"') {
                string();
            } else if (Character.isDigit(c)) {
                number();
            } else if (Character.isLetter(c) || c == '_') {
                word();
            } else {
                symbol(c);
            }
        }
        add(TokenType.NEWLINE, "\n", pos, pos);
        add(TokenType.EOF, "", pos, pos);
        return tokens;
    }

    private char peek(int offset) {
        int p = pos + offset;
        return p < src.length() ? src.charAt(p) : '\0';
    }

    private void add(TokenType type, String text, int start, int end) {
        tokens.add(new Token(type, text, line, start - lineStart + 1, start, end));
    }

    private JFlowException error(String message, String hint) {
        return new JFlowException("L001", line, pos - lineStart + 1, message, hint);
    }

    private void string() {
        int start = pos;
        int startLine = line;
        int startCol = pos - lineStart + 1;
        pos++;
        StringBuilder raw = new StringBuilder();
        while (true) {
            if (pos >= src.length()) {
                throw new JFlowException("L002", startLine, startCol, "This text never ends: a closing \" is missing",
                        "Add a \" at the end of the text.");
            }
            char c = src.charAt(pos);
            if (c == '"') {
                pos++;
                break;
            }
            if (c == '\\' && pos + 1 < src.length()) {
                raw.append(c).append(src.charAt(pos + 1));
                pos += 2;
                continue;
            }
            if (c == '\n') {
                line++;
                lineStart = pos + 1;
            }
            raw.append(c);
            pos++;
        }
        tokens.add(new Token(TokenType.STRING, raw.toString(), startLine, startCol, start, pos));
    }

    private void number() {
        int start = pos;
        while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '_')) {
            pos++;
        }
        if (pos < src.length() && src.charAt(pos) == '.' && Character.isDigit(peek(1))) {
            pos++;
            while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '_')) {
                pos++;
            }
        }
        add(TokenType.NUMBER, src.substring(start, pos).replace("_", ""), start, pos);
    }

    private void word() {
        int start = pos;
        while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_')) {
            pos++;
        }
        add(TokenType.WORD, src.substring(start, pos), start, pos);
    }

    private void symbol(char c) {
        int start = pos;
        char n = peek(1);
        switch (c) {
            case '(' -> {
                nesting++;
                single(TokenType.LPAREN, start);
            }
            case ')' -> {
                nesting = Math.max(0, nesting - 1);
                single(TokenType.RPAREN, start);
            }
            case '[' -> {
                nesting++;
                single(TokenType.LBRACKET, start);
            }
            case ']' -> {
                nesting = Math.max(0, nesting - 1);
                single(TokenType.RBRACKET, start);
            }
            case '{' -> {
                nesting++;
                single(TokenType.LBRACE, start);
            }
            case '}' -> {
                nesting = Math.max(0, nesting - 1);
                single(TokenType.RBRACE, start);
            }
            case ',' -> single(TokenType.COMMA, start);
            case ':' -> single(TokenType.COLON, start);
            case '+' -> single(TokenType.PLUS, start);
            case '-' -> single(TokenType.MINUS, start);
            case '*' -> single(TokenType.STAR, start);
            case '/' -> single(TokenType.SLASH, start);
            case '%' -> single(TokenType.PERCENT, start);
            case '.' -> {
                if (Character.isLetter(n) || n == '_') {
                    single(TokenType.DOT, start);
                } else {
                    // A full stop ends the sentence.
                    if (nesting == 0) {
                        add(TokenType.NEWLINE, ".", start, start + 1);
                    }
                    pos++;
                }
            }
            case '=' -> {
                if (n == '=') {
                    double_(TokenType.EQ, start);
                } else {
                    single(TokenType.ASSIGN, start);
                }
            }
            case '!' -> {
                if (n == '=') {
                    double_(TokenType.NEQ, start);
                } else {
                    single(TokenType.BANG, start);
                }
            }
            case '<' -> {
                if (n == '=') {
                    double_(TokenType.LE, start);
                } else {
                    single(TokenType.LT, start);
                }
            }
            case '>' -> {
                if (n == '=') {
                    double_(TokenType.GE, start);
                } else {
                    single(TokenType.GT, start);
                }
            }
            case '&' -> {
                if (n != '&') {
                    throw error("Unexpected '&'", "Use 'and' (or '&&') to combine conditions.");
                }
                double_(TokenType.ANDAND, start);
            }
            case '|' -> {
                if (n != '|') {
                    throw error("Unexpected '|'", "Use 'or' (or '||') to combine conditions.");
                }
                double_(TokenType.OROR, start);
            }
            default -> throw error("Unexpected character '" + c + "'", null);
        }
    }

    private void single(TokenType type, int start) {
        pos++;
        add(type, src.substring(start, pos), start, pos);
    }

    private void double_(TokenType type, int start) {
        pos += 2;
        add(type, src.substring(start, pos), start, pos);
    }
}
