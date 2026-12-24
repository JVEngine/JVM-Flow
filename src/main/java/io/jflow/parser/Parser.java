package io.jflow.parser;

import io.jflow.ast.Expr;
import io.jflow.ast.Program;
import io.jflow.ast.Stmt;
import io.jflow.diag.JFlowException;
import io.jflow.lexer.Lexer;
import io.jflow.lexer.Token;
import io.jflow.lexer.TokenType;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Hand-written recursive-descent parser for the English-like JFlow syntax.
 *
 * <p>Keywords are case-insensitive "soft" words. A small set of
 * {@link #RESERVED reserved} words (operators and structure) cannot be used as
 * names; everything else ({@code count}, {@code add}, {@code item}, ...) is only
 * treated as a keyword in the position where it makes sense, so it can still
 * be used as a variable or function name.
 */
public final class Parser {

    /** Words that may never be used as names. */
    public static final Set<String> RESERVED = Set.of(
            "and", "or", "not", "is", "plus", "minus", "times", "divided", "multiplied", "modulo", "mod",
            "of", "then", "otherwise", "else", "end", "true", "false", "yes", "no", "nothing", "null",
            "be", "to", "with", "joined", "contains", "equals", "intent", "define", "let", "set", "if",
            "while", "repeat", "until", "return", "use", "new", "call", "require", "ensure", "attempt",
            "fail", "say", "print", "show", "for", "each", "in", "from", "by", "stop", "skip", "means", "do");

    /** Reserved words that nevertheless start an expression. */
    private static final Set<String> VALUE_WORDS = Set.of(
            "true", "false", "yes", "no", "nothing", "null", "not", "call", "new");

    private static final Set<String> END_QUALIFIERS = Set.of(
            "if", "repeat", "while", "for", "each", "define", "function", "intent", "attempt", "count", "loop");

    private final List<Token> tokens;
    private final String source;
    private final int lineOffset;
    private int pos;

    private Parser(String source, int lineOffset) {
        this.source = source;
        this.tokens = Lexer.tokenize(source);
        this.lineOffset = lineOffset;
    }

    private Parser(String source, List<Token> tokens) {
        this.source = source;
        this.tokens = tokens;
        this.lineOffset = 0;
    }

    /** Parses a whole program. */
    public static Program parse(String source, String fileName) {
        Parser p = new Parser(source, 0);
        return new Program(fileName, source, p.statementsUntilEof());
    }

    /** Parses a list of statements, e.g. an intent body proposed by a resolver. */
    public static List<Stmt> parseStatements(String source) {
        return new Parser(source, 0).statementsUntilEof();
    }

    /**
     * Parses generated statements (an intent body) so that every statement and
     * diagnostic reports {@code line}, the line of the intent it implements.
     */
    public static List<Stmt> parseStatementsAt(String source, int line) {
        List<Token> moved = new ArrayList<>();
        for (Token t : Lexer.tokenize(source)) {
            moved.add(new Token(t.type(), t.text(), line, t.column(), t.start(), t.end()));
        }
        return new Parser(source, moved).statementsUntilEof();
    }

    /** Parses a single expression (used for text interpolation). */
    public static Expr parseExpression(String source, int line) {
        Parser p = new Parser(source, line - 1);
        p.skipNewlines();
        Expr e = p.expression();
        p.skipNewlines();
        if (!p.check(TokenType.EOF)) {
            throw p.error("Unexpected " + p.peek().describe() + " inside a {placeholder}", null);
        }
        return e;
    }

    // ------------------------------------------------------------------ helpers

    private Token peek() {
        return tokens.get(pos);
    }

    private Token peek(int offset) {
        return tokens.get(Math.min(pos + offset, tokens.size() - 1));
    }

    private Token advance() {
        Token t = tokens.get(pos);
        if (t.type() != TokenType.EOF) {
            pos++;
        }
        return t;
    }

    private Token previous() {
        return tokens.get(Math.max(0, pos - 1));
    }

    private boolean check(TokenType type) {
        return peek().type() == type;
    }

    private boolean checkWord(String word) {
        return peek().is(word);
    }

    private boolean match(TokenType type) {
        if (check(type)) {
            advance();
            return true;
        }
        return false;
    }

    private boolean matchWord(String... words) {
        for (String w : words) {
            if (peek().is(w)) {
                advance();
                return true;
            }
        }
        return false;
    }

    private int line() {
        return peek().line() + lineOffset;
    }

    private JFlowException error(String message, String hint) {
        Token t = peek();
        return new JFlowException("P001", t.line() + lineOffset, t.column(), message, hint);
    }

    private Token expect(TokenType type, String what) {
        if (!check(type)) {
            throw error("Expected " + what + " but found " + peek().describe(), null);
        }
        return advance();
    }

    private void expectWord(String word, String hint) {
        if (!matchWord(word)) {
            throw error("Expected '" + word + "' but found " + peek().describe(), hint);
        }
    }

    private String name(String role) {
        Token t = peek();
        if (t.type() != TokenType.WORD) {
            throw error("Expected " + role + " but found " + t.describe(), null);
        }
        if (RESERVED.contains(t.lower())) {
            throw error("'" + t.text() + "' is a reserved word and cannot be used as " + role,
                    "Choose another name, e.g. '" + t.text() + "_value'.");
        }
        advance();
        return t.text();
    }

    private void skipNewlines() {
        while (check(TokenType.NEWLINE)) {
            advance();
        }
    }

    private void endSentence() {
        if (check(TokenType.EOF)) {
            return;
        }
        if (!check(TokenType.NEWLINE)) {
            throw error("Unexpected " + peek().describe() + "; expected the sentence to end here",
                    "Put each instruction on its own line or end it with a period.");
        }
        skipNewlines();
    }

    private void optionalHeaderEnd() {
        matchWord("do");
        match(TokenType.COLON);
        match(TokenType.COMMA);
    }

    private boolean startsExpression(Token t) {
        return switch (t.type()) {
            case NUMBER, STRING, LPAREN, LBRACKET, LBRACE, MINUS, BANG -> true;
            case WORD -> !RESERVED.contains(t.lower()) || VALUE_WORDS.contains(t.lower());
            default -> false;
        };
    }

    // --------------------------------------------------------------- statements

    private List<Stmt> statementsUntilEof() {
        List<Stmt> out = new ArrayList<>();
        skipNewlines();
        while (!check(TokenType.EOF)) {
            out.add(statement());
            endSentence();
        }
        return out;
    }

    private List<Stmt> block(int startLine, String opener, String... terminators) {
        List<Stmt> out = new ArrayList<>();
        skipNewlines();
        while (true) {
            if (check(TokenType.EOF)) {
                throw new JFlowException("P002", startLine + lineOffset, 0,
                        "The '" + opener + "' block that starts here is never closed",
                        "Add a line with 'end' after the last instruction of the block.");
            }
            for (String term : terminators) {
                if (checkWord(term)) {
                    return out;
                }
            }
            out.add(statement());
            endSentence();
        }
    }

    private void expectEnd(String opener) {
        expectWord("end", "Close the '" + opener + "' block with 'end'.");
        if (check(TokenType.WORD) && END_QUALIFIERS.contains(peek().lower())) {
            advance();
        }
    }

    private Stmt statement() {
        Token t = peek();
        if (t.type() == TokenType.WORD) {
            switch (t.lower()) {
                case "let":
                    return let();
                case "set":
                    return set();
                case "say":
                case "print":
                case "show":
                    return say();
                case "if":
                    return ifStmt(false);
                case "repeat":
                    return repeat();
                case "while":
                    return whileStmt();
                case "for":
                    return forEach();
                case "define":
                    return define();
                case "return":
                    advance();
                    return returnStmt(t.line());
                case "stop":
                    advance();
                    return new Stmt.Stop(t.line() + lineOffset);
                case "skip":
                    advance();
                    return new Stmt.Skip(t.line() + lineOffset);
                case "use":
                    return use();
                case "require":
                case "ensure":
                    return contract();
                case "attempt":
                    return attempt();
                case "fail":
                    advance();
                    return new Stmt.Fail(expression(), t.line() + lineOffset);
                case "intent":
                    return intent();
                default:
                    break;
            }
            Token next = peek(1);
            boolean callLike = next.type() == TokenType.LPAREN || next.type() == TokenType.ASSIGN
                    || next.type() == TokenType.DOT;
            switch (t.lower()) {
                case "example":
                    if (next.type() == TokenType.WORD && peek(2).type() == TokenType.LPAREN) {
                        advance();
                        Expr call = expression();
                        if (!(call instanceof Expr.Call c) || !(c.callee() instanceof Expr.Variable v)) {
                            throw error("An example must call a named intent", null);
                        }
                        expectWord("expect", "Write: example intent_name(inputs) expect result");
                        return new Stmt.Example(v.name(), List.copyOf(c.args()), expression(), t.line() + lineOffset);
                    }
                    break;
                case "give":
                    if (next.is("back")) {
                        advance();
                        advance();
                        return returnStmt(t.line());
                    }
                    break;
                case "ask":
                    if (next.type() == TokenType.STRING) {
                        return ask();
                    }
                    break;
                case "count":
                    if (next.type() == TokenType.WORD && peek(2).is("from")) {
                        return countLoop();
                    }
                    break;
                case "add":
                    if (!callLike) {
                        return addTo();
                    }
                    break;
                case "remove":
                    if (!callLike) {
                        return removeFrom();
                    }
                    break;
                case "increase":
                case "decrease":
                    if (next.type() == TokenType.WORD && peek(2).is("by")) {
                        return change();
                    }
                    break;
                default:
                    if (next.type() == TokenType.ASSIGN && !RESERVED.contains(t.lower())) {
                        String n = name("a variable name");
                        advance();
                        return new Stmt.Set(n, expression(), t.line() + lineOffset);
                    }
                    break;
            }
        }
        return expressionStatement();
    }

    private Stmt expressionStatement() {
        Token first = peek();
        if (!startsExpression(first)) {
            throw error("I don't understand a sentence starting with " + first.describe(),
                    "Sentences start with words like let, set, say, if, repeat, for each, define, intent ...");
        }
        Expr e = expression();
        if (!check(TokenType.NEWLINE) && !check(TokenType.EOF) && e instanceof Expr.Variable v) {
            throw error("I don't know how to '" + v.name() + " " + peek().text() + " ...'",
                    "If '" + v.name() + "' is a function, write " + v.name() + "(...) or 'call " + v.name()
                            + " with ...'. To describe new behaviour in plain words, declare an intent: "
                            + "intent \"...\" ... end");
        }
        return new Stmt.ExprStmt(e, first.line() + lineOffset);
    }

    private Stmt let() {
        int line = advance().line() + lineOffset;
        String n = name("a variable name");
        if (!match(TokenType.ASSIGN)) {
            if (matchWord("be")) {
                if (matchWord("equal")) {
                    expectWord("to", null);
                }
            } else if (matchWord("equal")) {
                expectWord("to", null);
            } else {
                throw error("Expected 'be' after 'let " + n + "'", "Write: let " + n + " be <value>");
            }
        }
        return new Stmt.Let(n, expression(), line);
    }

    private Stmt set() {
        int line = advance().line() + lineOffset;
        if (checkWord("item") && startsExpression(peek(1)) && peek(1).type() != TokenType.MINUS) {
            advance();
            Expr index = additive();
            expectWord("of", "Write: set item <position> of <list> to <value>");
            Expr target = postfix();
            expectWord("to", "Write: set item <position> of <list> to <value>");
            return new Stmt.SetItem(target, index, expression(), line);
        }
        String n = name("a variable name");
        if (!match(TokenType.ASSIGN)) {
            expectWord("to", "Write: set " + n + " to <value>");
        }
        return new Stmt.Set(n, expression(), line);
    }

    private Stmt say() {
        int line = advance().line() + lineOffset;
        List<Expr> values = new ArrayList<>();
        if (!check(TokenType.NEWLINE) && !check(TokenType.EOF)) {
            values.add(expression());
            while (match(TokenType.COMMA)) {
                values.add(expression());
            }
        }
        return new Stmt.Say(values, line);
    }

    private Stmt ask() {
        int line = advance().line() + lineOffset;
        Expr prompt = primary();
        if (!matchWord("into", "as")) {
            throw error("Expected 'into' after the question", "Write: ask \"What is your name?\" into name");
        }
        return new Stmt.Ask(prompt, name("a variable name"), line);
    }

    private Stmt ifStmt(boolean chained) {
        int line = advance().line() + lineOffset;
        Expr cond = expression();
        matchWord("then");
        match(TokenType.COMMA);
        match(TokenType.COLON);
        if (!chained && !check(TokenType.NEWLINE) && !check(TokenType.EOF)) {
            // Inline form: if x is 1 then say "one" otherwise say "other"
            Stmt then = statement();
            List<Stmt> otherwise = List.of();
            if (inlineOtherwiseOnNextLine()) {
                while (check(TokenType.NEWLINE)) {
                    advance();
                }
            }
            if (matchWord("otherwise", "else")) {
                match(TokenType.COMMA);
                otherwise = List.of(statement());
            }
            return new Stmt.If(cond, List.of(then), otherwise, line);
        }
        endSentence();
        List<Stmt> then = block(line, "if", "otherwise", "else", "end");
        List<Stmt> otherwise = List.of();
        if (matchWord("otherwise", "else")) {
            if (checkWord("if")) {
                otherwise = List.of(ifStmt(true));
                return new Stmt.If(cond, then, otherwise, line);
            }
            match(TokenType.COMMA);
            match(TokenType.COLON);
            endSentence();
            otherwise = block(line, "if", "end");
        }
        expectEnd("if");
        return new Stmt.If(cond, then, otherwise, line);
    }

    /**
     * After an inline {@code if ... then <sentence>}, a following line
     * {@code otherwise <sentence>} (or {@code otherwise if ... then <sentence>})
     * continues the same decision. A bare {@code otherwise} line belongs to an
     * enclosing block {@code if}.
     */
    private boolean inlineOtherwiseOnNextLine() {
        int i = pos;
        if (tokens.get(i).type() != TokenType.NEWLINE) {
            return false;
        }
        while (tokens.get(i).type() == TokenType.NEWLINE) {
            i++;
        }
        Token t = tokens.get(i);
        if (t.type() != TokenType.WORD || !(t.is("otherwise") || t.is("else"))) {
            return false;
        }
        i++;
        if (tokens.get(i).type() == TokenType.COMMA) {
            i++;
        }
        Token first = tokens.get(i);
        if (first.type() == TokenType.NEWLINE || first.type() == TokenType.EOF || first.type() == TokenType.COLON) {
            return false;
        }
        if (!first.is("if")) {
            return true;
        }
        for (int k = i + 1; tokens.get(k).type() != TokenType.NEWLINE && tokens.get(k).type() != TokenType.EOF; k++) {
            if (tokens.get(k).is("then")) {
                TokenType next = tokens.get(k + 1).type();
                return next != TokenType.NEWLINE && next != TokenType.EOF && next != TokenType.COLON;
            }
        }
        return false;
    }

    private Stmt repeat() {
        int line = advance().line() + lineOffset;
        if (matchWord("while")) {
            return loopBody(line, "repeat", expression(), false);
        }
        if (matchWord("until")) {
            return loopBody(line, "repeat", expression(), true);
        }
        Expr count = expression();
        expectWord("times", "Write: repeat 3 times");
        optionalHeaderEnd();
        endSentence();
        List<Stmt> body = block(line, "repeat", "end");
        expectEnd("repeat");
        return new Stmt.RepeatTimes(count, body, line);
    }

    private Stmt whileStmt() {
        int line = advance().line() + lineOffset;
        return loopBody(line, "while", expression(), false);
    }

    private Stmt loopBody(int line, String opener, Expr cond, boolean until) {
        optionalHeaderEnd();
        endSentence();
        List<Stmt> body = block(line, opener, "end");
        expectEnd(opener);
        return new Stmt.While(cond, until, body, line);
    }

    private Stmt forEach() {
        int line = advance().line() + lineOffset;
        matchWord("each");
        String var = name("a loop variable name");
        expectWord("in", "Write: for each item in items");
        Expr iterable = expression();
        optionalHeaderEnd();
        endSentence();
        List<Stmt> body = block(line, "for each", "end");
        expectEnd("for each");
        return new Stmt.ForEach(var, iterable, body, line);
    }

    private Stmt countLoop() {
        int line = advance().line() + lineOffset;
        String var = name("a counter name");
        expectWord("from", null);
        Expr from = expression();
        expectWord("to", "Write: count i from 1 to 10");
        Expr to = expression();
        Expr step = null;
        if (matchWord("by")) {
            step = expression();
        }
        optionalHeaderEnd();
        endSentence();
        List<Stmt> body = block(line, "count", "end");
        expectEnd("count");
        return new Stmt.CountLoop(var, from, to, step, body, line);
    }

    private List<String> params() {
        List<String> params = new ArrayList<>();
        if (match(TokenType.LPAREN)) {
            if (!check(TokenType.RPAREN)) {
                do {
                    params.add(name("a parameter name"));
                } while (match(TokenType.COMMA));
            }
            expect(TokenType.RPAREN, "')'");
            return params;
        }
        if (matchWord("with", "taking", "using", "given")) {
            params.add(name("a parameter name"));
            while (match(TokenType.COMMA) || matchWord("and")) {
                params.add(name("a parameter name"));
            }
        }
        return params;
    }

    private Stmt define() {
        int line = advance().line() + lineOffset;
        matchWord("function");
        String n = name("a function name");
        List<String> params = params();
        optionalHeaderEnd();
        endSentence();
        List<Stmt> body = block(line, "define", "end");
        expectEnd("define");
        return new Stmt.FunctionDef(n, params, body, line);
    }

    private Stmt returnStmt(int line) {
        Expr value = null;
        if (!check(TokenType.NEWLINE) && !check(TokenType.EOF)) {
            value = expression();
        }
        return new Stmt.Return(value, line + lineOffset);
    }

    private Stmt addTo() {
        int line = advance().line() + lineOffset;
        Expr value = expression();
        expectWord("to", "Write: add <value> to <list>");
        return new Stmt.AddTo(value, expression(), line);
    }

    private Stmt removeFrom() {
        int line = advance().line() + lineOffset;
        Expr value = expression();
        expectWord("from", "Write: remove <value> from <list>");
        return new Stmt.RemoveFrom(value, expression(), line);
    }

    private Stmt change() {
        Token verb = advance();
        String n = name("a variable name");
        expectWord("by", null);
        return new Stmt.Change(n, expression(), verb.is("increase"), verb.line() + lineOffset);
    }

    private Stmt use() {
        int line = advance().line() + lineOffset;
        Token lang = peek();
        if (lang.type() != TokenType.WORD) {
            throw error("Expected a language after 'use'", "Write: use java \"java.util.ArrayList\"");
        }
        advance();
        matchWord("package", "class", "library", "module");
        Token path = expect(TokenType.STRING, "the package or class name in quotes");
        String alias = null;
        if (matchWord("as")) {
            alias = name("an alias");
        }
        return new Stmt.Use(lang.lower(), path.text(), alias, line);
    }

    private Stmt.Contract contract() {
        Token kw = advance();
        int startIdx = pos;
        Expr cond = expression();
        String text = sourceText(startIdx, pos - 1);
        Expr message = null;
        if (matchWord("otherwise", "else")) {
            matchWord("say");
            message = expression();
        }
        return new Stmt.Contract(cond, message, text, kw.is("ensure"), kw.line() + lineOffset);
    }

    private String sourceText(int fromToken, int toToken) {
        if (toToken < fromToken) {
            return "";
        }
        return source.substring(tokens.get(fromToken).start(), tokens.get(toToken).end()).trim();
    }

    private Stmt attempt() {
        int line = advance().line() + lineOffset;
        match(TokenType.COLON);
        endSentence();
        List<Stmt> body = block(line, "attempt", "on", "end");
        String errName = null;
        List<Stmt> handler = List.of();
        if (matchWord("on")) {
            if (!matchWord("failure", "error", "fail")) {
                throw error("Expected 'on failure'", null);
            }
            if (matchWord("as")) {
                errName = name("a name for the failure");
            }
            match(TokenType.COLON);
            endSentence();
            handler = block(line, "attempt", "end");
        }
        expectEnd("attempt");
        return new Stmt.Attempt(body, errName, handler, line);
    }

    private Stmt intent() {
        int line = advance().line() + lineOffset;
        String n = null;
        List<String> params = List.of();
        if (check(TokenType.WORD)) {
            n = name("an intent name");
            params = params();
            if (!match(TokenType.COLON)) {
                matchWord("means", "is", "to");
            }
        }
        Token goal = expect(TokenType.STRING, "the goal of the intent in quotes, e.g. intent \"greet the user\"");
        match(TokenType.COLON);
        List<Stmt> all;
        if (checkWord("end")) {
            all = List.of();
        } else {
            endSentence();
            all = block(line, "intent", "end");
        }
        expectEnd("intent");
        List<Stmt.Contract> requires = new ArrayList<>();
        List<Stmt.Contract> ensures = new ArrayList<>();
        List<Stmt> body = new ArrayList<>();
        for (Stmt s : all) {
            if (s instanceof Stmt.Contract c) {
                (c.ensure() ? ensures : requires).add(c);
            } else {
                body.add(s);
            }
        }
        String goalText = goal.text().replace("\\\"", "\"").strip().replaceAll("\\s+", " ");
        return new Stmt.Intent(n, params, goalText, requires, ensures, body, line);
    }

    // -------------------------------------------------------------- expressions

    public Expr expression() {
        return or();
    }

    private Expr or() {
        Expr left = and();
        while (check(TokenType.OROR) || checkWord("or")) {
            int line = advance().line() + lineOffset;
            left = new Expr.Binary("or", left, and(), line);
        }
        return left;
    }

    private Expr and() {
        Expr left = not();
        while (check(TokenType.ANDAND) || checkWord("and")) {
            int line = advance().line() + lineOffset;
            left = new Expr.Binary("and", left, not(), line);
        }
        return left;
    }

    private Expr not() {
        if (check(TokenType.BANG) || checkWord("not")) {
            int line = advance().line() + lineOffset;
            return new Expr.Unary("not", not(), line);
        }
        return comparison();
    }

    private Expr comparison() {
        Expr left = additive();
        int line = line();
        if (matchWord("is")) {
            boolean negate = matchWord("not");
            Expr result;
            if (matchWord("greater", "more", "bigger", "larger")) {
                matchWord("than");
                result = new Expr.Binary(orEqual() ? ">=" : ">", left, additive(), line);
            } else if (matchWord("less", "fewer", "smaller")) {
                matchWord("than");
                result = new Expr.Binary(orEqual() ? "<=" : "<", left, additive(), line);
            } else if (checkWord("at") && (peek(1).is("least") || peek(1).is("most"))) {
                advance();
                String op = advance().is("least") ? ">=" : "<=";
                result = new Expr.Binary(op, left, additive(), line);
            } else if (checkWord("equal") && peek(1).is("to")) {
                advance();
                advance();
                result = new Expr.Binary("==", left, additive(), line);
            } else if ((checkWord("even") || checkWord("odd") || checkWord("empty"))
                    && !peek(1).is("list") && !peek(1).is("map")) {
                result = new Expr.Unary(advance().lower(), left, line);
            } else if (matchWord("in")) {
                result = new Expr.Binary("contains", additive(), left, line);
            } else {
                result = new Expr.Binary("==", left, additive(), line);
            }
            return negate ? new Expr.Unary("not", result, line) : result;
        }
        if (matchWord("equals")) {
            return new Expr.Binary("==", left, additive(), line);
        }
        if (matchWord("contains")) {
            return new Expr.Binary("contains", left, additive(), line);
        }
        String op = switch (peek().type()) {
            case EQ -> "==";
            case NEQ -> "!=";
            case LT -> "<";
            case GT -> ">";
            case LE -> "<=";
            case GE -> ">=";
            default -> null;
        };
        if (op != null) {
            advance();
            return new Expr.Binary(op, left, additive(), line);
        }
        return left;
    }

    private boolean orEqual() {
        if (checkWord("or") && peek(1).is("equal")) {
            advance();
            advance();
            matchWord("to");
            return true;
        }
        return false;
    }

    private Expr additive() {
        Expr left = multiplicative();
        while (true) {
            int line = line();
            if (match(TokenType.PLUS) || matchWord("plus")) {
                left = new Expr.Binary("+", left, multiplicative(), line);
            } else if (match(TokenType.MINUS) || matchWord("minus")) {
                left = new Expr.Binary("-", left, multiplicative(), line);
            } else if (checkWord("joined") && peek(1).is("with")) {
                advance();
                advance();
                left = new Expr.Binary("concat", left, multiplicative(), line);
            } else {
                return left;
            }
        }
    }

    private Expr multiplicative() {
        Expr left = unary();
        while (true) {
            int line = line();
            String op = null;
            if (match(TokenType.STAR)) {
                op = "*";
            } else if (match(TokenType.SLASH)) {
                op = "/";
            } else if (match(TokenType.PERCENT)) {
                op = "%";
            } else if (checkWord("times") && startsExpression(peek(1))) {
                advance();
                op = "*";
            } else if (checkWord("multiplied") && peek(1).is("by")) {
                advance();
                advance();
                op = "*";
            } else if (checkWord("divided") && peek(1).is("by")) {
                advance();
                advance();
                op = "/";
            } else if (matchWord("modulo", "mod")) {
                op = "%";
            }
            if (op == null) {
                return left;
            }
            left = new Expr.Binary(op, left, unary(), line);
        }
    }

    private Expr unary() {
        if (check(TokenType.MINUS)) {
            int line = advance().line() + lineOffset;
            return new Expr.Unary("neg", unary(), line);
        }
        return postfix();
    }

    private Expr postfix() {
        Expr e = primary();
        while (true) {
            if (check(TokenType.DOT)) {
                advance();
                Token member = expect(TokenType.WORD, "a member name after '.'");
                e = new Expr.Member(e, member.text(), member.line() + lineOffset);
            } else if (check(TokenType.LPAREN)) {
                int line = advance().line() + lineOffset;
                List<Expr> args = new ArrayList<>();
                if (!check(TokenType.RPAREN)) {
                    do {
                        args.add(expression());
                    } while (match(TokenType.COMMA));
                }
                expect(TokenType.RPAREN, "')'");
                e = new Expr.Call(e, args, line);
            } else {
                return e;
            }
        }
    }

    private List<Expr> withArguments() {
        List<Expr> args = new ArrayList<>();
        args.add(comparison());
        while (match(TokenType.COMMA) || matchWord("and")) {
            args.add(comparison());
        }
        return args;
    }

    private Expr qualifiedName() {
        Token first = peek();
        Expr e = new Expr.Variable(name("a name"), first.line() + lineOffset);
        while (check(TokenType.DOT)) {
            advance();
            Token member = expect(TokenType.WORD, "a member name after '.'");
            e = new Expr.Member(e, member.text(), member.line() + lineOffset);
        }
        return e;
    }

    private Expr primary() {
        Token t = peek();
        int line = t.line() + lineOffset;
        switch (t.type()) {
            case NUMBER -> {
                advance();
                if (t.text().contains(".")) {
                    return new Expr.Literal(Double.parseDouble(t.text()), line);
                }
                try {
                    return new Expr.Literal(Long.parseLong(t.text()), line);
                } catch (NumberFormatException ex) {
                    return new Expr.Literal(Double.parseDouble(t.text()), line);
                }
            }
            case STRING -> {
                advance();
                return interpolate(t.text(), line);
            }
            case LPAREN -> {
                advance();
                Expr e = expression();
                expect(TokenType.RPAREN, "')'");
                return e;
            }
            case LBRACKET -> {
                advance();
                List<Expr> items = new ArrayList<>();
                if (!check(TokenType.RBRACKET)) {
                    do {
                        if (check(TokenType.RBRACKET)) {
                            break;
                        }
                        items.add(expression());
                    } while (match(TokenType.COMMA));
                }
                expect(TokenType.RBRACKET, "']'");
                return new Expr.ListLiteral(items, line);
            }
            case LBRACE -> {
                advance();
                List<Expr> keys = new ArrayList<>();
                List<Expr> values = new ArrayList<>();
                if (!check(TokenType.RBRACE)) {
                    do {
                        if (check(TokenType.RBRACE)) {
                            break;
                        }
                        Token k = advance();
                        if (k.type() == TokenType.STRING) {
                            keys.add(interpolate(k.text(), k.line() + lineOffset));
                        } else if (k.type() == TokenType.WORD || k.type() == TokenType.NUMBER) {
                            keys.add(new Expr.Literal(k.text(), k.line() + lineOffset));
                        } else {
                            throw error("Expected a key in the record", null);
                        }
                        expect(TokenType.COLON, "':' after the key");
                        values.add(expression());
                    } while (match(TokenType.COMMA));
                }
                expect(TokenType.RBRACE, "'}'");
                return new Expr.MapLiteral(keys, values, line);
            }
            case WORD -> {
                return wordPrimary(t, line);
            }
            default -> throw error("Expected a value but found " + t.describe(), null);
        }
    }

    private Expr wordPrimary(Token t, int line) {
        switch (t.lower()) {
            case "true", "yes" -> {
                advance();
                return new Expr.Literal(Boolean.TRUE, line);
            }
            case "false", "no" -> {
                advance();
                return new Expr.Literal(Boolean.FALSE, line);
            }
            case "nothing", "null" -> {
                advance();
                return new Expr.Literal(null, line);
            }
            case "call" -> {
                advance();
                Expr callee = qualifiedName();
                List<Expr> args = matchWord("with") ? withArguments() : List.of();
                return new Expr.Call(callee, args, line);
            }
            case "new" -> {
                advance();
                Expr type = qualifiedName();
                List<Expr> args = new ArrayList<>();
                if (match(TokenType.LPAREN)) {
                    if (!check(TokenType.RPAREN)) {
                        do {
                            args.add(expression());
                        } while (match(TokenType.COMMA));
                    }
                    expect(TokenType.RPAREN, "')'");
                } else if (matchWord("with")) {
                    args = withArguments();
                }
                return new Expr.New(type, args, line);
            }
            case "empty" -> {
                if (peek(1).is("list")) {
                    advance();
                    advance();
                    return new Expr.ListLiteral(List.of(), line);
                }
                if (peek(1).is("map") || peek(1).is("record")) {
                    advance();
                    advance();
                    return new Expr.MapLiteral(List.of(), List.of(), line);
                }
            }
            case "item" -> {
                Token n = peek(1);
                if (startsExpression(n) && n.type() != TokenType.MINUS) {
                    advance();
                    Expr index = additive();
                    expectWord("of", "Write: item <position> of <list>");
                    return new Expr.Index(postfix(), index, line);
                }
            }
            default -> {
            }
        }
        if (RESERVED.contains(t.lower())) {
            throw error("Expected a value but found the word '" + t.text() + "'", null);
        }
        advance();
        if (checkWord("of") && startsExpression(peek(1))) {
            advance();
            return new Expr.Call(new Expr.Variable(t.text(), line), List.of(unary()), line);
        }
        return new Expr.Variable(t.text(), line);
    }

    /** Decodes escapes and splits {@code {placeholders}} into expressions. */
    private Expr interpolate(String raw, int line) {
        List<Expr> parts = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char e = raw.charAt(++i);
                switch (e) {
                    case 'n' -> text.append('\n');
                    case 't' -> text.append('\t');
                    case 'r' -> text.append('\r');
                    default -> text.append(e);
                }
            } else if (c == '{') {
                int close = raw.indexOf('}', i + 1);
                if (close < 0) {
                    throw new JFlowException("P003", line, 0, "A '{' placeholder in the text is never closed",
                            "Close it with '}' or write \\{ for a literal brace.");
                }
                if (!text.isEmpty()) {
                    parts.add(new Expr.Literal(text.toString(), line));
                    text.setLength(0);
                }
                parts.add(parseExpression(raw.substring(i + 1, close), line));
                i = close;
            } else {
                text.append(c);
            }
        }
        if (parts.isEmpty()) {
            return new Expr.Literal(text.toString(), line);
        }
        if (!text.isEmpty()) {
            parts.add(new Expr.Literal(text.toString(), line));
        }
        return new Expr.Interpolation(parts, line);
    }
}
