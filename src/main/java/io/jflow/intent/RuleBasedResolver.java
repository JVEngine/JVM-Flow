package io.jflow.intent;

import io.jflow.ast.Expr;
import io.jflow.ast.Stmt;
import io.jflow.parser.Parser;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A deterministic, offline resolver: it recognises common goals written in
 * plain English and expands them into JFlow statements. Because it never
 * guesses, it is allowed during a normal build; anything it cannot handle is
 * left for {@code jflow resolve} (AI) or for a hand-written body.
 *
 * <p>Rules are tried in order; the first rule that produces code wins. Extra
 * rules can be added with {@link #add(Rule)}.
 */
public final class RuleBasedResolver implements IntentResolver {

    /** One rule: returns a body for the goal or {@code null} when it does not apply. */
    @FunctionalInterface
    public interface Rule {
        String apply(Goal goal);
    }

    /**
     * The goal being resolved plus helpers to turn words into JFlow
     * expressions. {@code emit} produces {@code return x} for named intents
     * (they behave like functions) and {@code say x} for anonymous ones.
     */
    public static final class Goal {
        private final ResolutionRequest request;
        private final String original;
        private final String text;

        Goal(ResolutionRequest request) {
            this.request = request;
            this.text = request.normalizedGoal();
            String o = request.intent().goal().trim().replaceAll("\\s+", " ");
            while (!o.isEmpty() && ".!?;".indexOf(o.charAt(o.length() - 1)) >= 0) {
                o = o.substring(0, o.length() - 1).trim();
            }
            this.original = o.length() == text.length() ? o : text;
        }

        /** A captured group with its original capitalisation. */
        public String raw(Matcher m, int group) {
            return original.substring(m.start(group), m.end(group));
        }

        /**
         * Parses a phrase as a JFlow expression when every name in it is known
         * ({@code "total plus 1"}); returns {@code null} otherwise.
         */
        public String expression(String phrase) {
            try {
                Expr e = Parser.parseExpression(phrase, 1);
                return names(e) ? phrase : null;
            } catch (RuntimeException e) {
                return null;
            }
        }

        private boolean names(Expr e) {
            if (e instanceof Expr.Variable v) {
                return request.knownNames().contains(v.name());
            } else if (e instanceof Expr.Literal) {
                return true;
            } else if (e instanceof Expr.Binary b) {
                return names(b.left()) && names(b.right());
            } else if (e instanceof Expr.Unary u) {
                return names(u.operand());
            } else if (e instanceof Expr.Interpolation i) {
                return i.parts().stream().allMatch(this::names);
            } else if (e instanceof Expr.ListLiteral l) {
                return l.items().stream().allMatch(this::names);
            } else if (e instanceof Expr.Index ix) {
                return names(ix.target()) && names(ix.index());
            } else if (e instanceof Expr.Member m) {
                return names(m.target());
            } else if (e instanceof Expr.Call c) {
                return names(c.callee()) && c.args().stream().allMatch(this::names);
            }
            return false;
        }

        public String text() {
            return text;
        }

        public Stmt.Intent intent() {
            return request.intent();
        }

        public boolean named() {
            return request.intent().name() != null;
        }

        public List<String> params() {
            return request.intent().params();
        }

        public Matcher match(String regex) {
            Matcher m = Pattern.compile(regex).matcher(text);
            return m.matches() ? m : null;
        }

        public String emit(String expr) {
            return (named() ? "return " : "say ") + expr;
        }

        /**
         * Turns a phrase such as {@code "the numbers"}, {@code "n"} or
         * {@code "42"} into an expression; {@code fallback} is the index of the
         * parameter to use when the phrase is a description ("a number") rather
         * than a name. Returns {@code null} when unsure.
         */
        public String operand(String phrase, int fallback) {
            String p = phrase.trim().replaceAll("^(the|a|an|given|of|list of|numbers? in|items? in)\\s+", "");
            p = p.replaceAll("^(the|a|an|given)\\s+", "").trim();
            if (p.matches("-?\\d+(\\.\\d+)?")) {
                return p;
            }
            if (p.matches("\"[^\"]*\"")) {
                return p;
            }
            if (request.knownNames().contains(p)) {
                return p;
            }
            for (String name : new java.util.TreeSet<>(request.knownNames())) {
                if (name.equalsIgnoreCase(p)) {
                    return name;
                }
            }
            if (fallback >= 0 && fallback < params().size()) {
                return params().get(fallback);
            }
            return null;
        }
    }

    private final List<Rule> rules = new ArrayList<>();

    public RuleBasedResolver() {
        installDefaults();
    }

    public RuleBasedResolver add(Rule rule) {
        rules.add(rule);
        return this;
    }

    @Override
    public String name() {
        return "rules";
    }

    @Override
    public boolean deterministic() {
        return true;
    }

    @Override
    public Optional<String> propose(ResolutionRequest request) {
        if (request.isRepair()) {
            return Optional.empty();
        }
        Goal goal = new Goal(request);
        for (Rule rule : rules) {
            String body = rule.apply(goal);
            if (body != null) {
                return Optional.of(body);
            }
        }
        return Optional.empty();
    }

    private static final String VERB = "(?:compute|calculate|find|get|return|give back|work out|determine)\\s+";

    private void installDefaults() {
        // say / print / show <text or expression>
        add(g -> {
            Matcher m = g.match("(?:say|print|show|display|output)\\s+(.+)");
            if (m == null) {
                return null;
            }
            String what = g.raw(m, 1);
            String expr = g.expression(what);
            if (expr == null) {
                String op = g.operand(what, -1);
                expr = op != null ? op : quote(capitalize(what.replaceAll("^\"|\"$", "")));
            }
            return "say " + expr;
        });
        // greet <someone>
        add(g -> {
            Matcher m = g.match("(?:greet|say hello to|welcome)\\s+(.+)");
            if (m == null) {
                return null;
            }
            String who = g.operand(m.group(1), 0);
            String text = who != null && !who.startsWith("\"") && !who.matches("-?\\d.*")
                    ? "\"Hello, {" + who + "}!\""
                    : quote("Hello, " + capitalize(g.raw(m, 1).replaceAll("^the\\s+", "").replace("\"", "")) + "!");
            return g.named() ? "return " + text : "say " + text;
        });
        // factorial of n
        add(g -> {
            Matcher m = g.match("(?:" + VERB + ")?(?:the\\s+)?factorial\\s+of\\s+(.+)");
            String n = m == null ? null : g.operand(m.group(1), 0);
            if (n == null) {
                return null;
            }
            return "let product be 1\n"
                    + "count i from 2 to " + n + "\n"
                    + "  set product to product times i\n"
                    + "end\n"
                    + g.emit("product");
        });
        // n-th fibonacci number
        add(g -> {
            Matcher m = g.match("(?:" + VERB + ")?(?:the\\s+)?(?:fibonacci(?:\\s+number)?\\s+(?:of\\s+|number\\s+)?(.+)"
                    + "|(.+?)(?:st|nd|rd|th)?\\s+fibonacci\\s+number)");
            if (m == null) {
                return null;
            }
            String n = g.operand(m.group(1) != null ? m.group(1) : m.group(2), 0);
            if (n == null) {
                return null;
            }
            return "let a be 0\n"
                    + "let b be 1\n"
                    + "repeat " + n + " times\n"
                    + "  let next be a plus b\n"
                    + "  set a to b\n"
                    + "  set b to next\n"
                    + "end\n"
                    + g.emit("a");
        });
        // is n prime
        add(g -> {
            Matcher m = g.match("(?:check\\s+(?:if|whether)\\s+|is\\s+)?(.+?)\\s+(?:is\\s+)?(?:a\\s+)?prime(?:\\s+number)?");
            String n = m == null ? null : g.operand(m.group(1), 0);
            if (n == null) {
                return null;
            }
            String body = "let prime be " + n + " is at least 2\n"
                    + "let d be 2\n"
                    + "while prime and d times d is at most " + n + "\n"
                    + "  if " + n + " modulo d is 0 then set prime to false\n"
                    + "  increase d by 1\n"
                    + "end\n";
            return body + g.emit("prime");
        });
        // n is even / odd
        add(g -> {
            Matcher m = g.match("(?:check\\s+(?:if|whether)\\s+|is\\s+)?(.+?)\\s+(?:is\\s+)?(even|odd)");
            String n = m == null ? null : g.operand(m.group(1), 0);
            return n == null ? null : g.emit(n + " is " + m.group(2));
        });
        // sum/total/max/min/average/length of xs
        add(g -> {
            Matcher m = g.match("(?:" + VERB + ")?(?:the\\s+)?(sum|total|maximum|largest|biggest|max|minimum|smallest|min"
                    + "|average|mean|length|size|number of items|count)\\s+(?:of|in)\\s+(.+)");
            String xs = m == null ? null : g.operand(m.group(2), 0);
            if (xs == null) {
                return null;
            }
            String fn = switch (m.group(1)) {
                case "sum", "total" -> "sum";
                case "maximum", "largest", "biggest", "max" -> "max";
                case "minimum", "smallest", "min" -> "min";
                case "average", "mean" -> "average";
                default -> "length";
            };
            return g.emit(fn + "(" + xs + ")");
        });
        // sort / reverse xs
        add(g -> {
            Matcher m = g.match("(sort|reverse)\\s+(.+?)(?:\\s+in\\s+(ascending|descending)\\s+order)?");
            String xs = m == null ? null : g.operand(m.group(2), 0);
            if (xs == null) {
                return null;
            }
            String expr = m.group(1).equals("sort") ? "sorted(" + xs + ")" : "reversed(" + xs + ")";
            if ("descending".equals(m.group(3))) {
                expr = "reversed(" + expr + ")";
            }
            return g.emit(expr);
        });
        // square / double of n
        add(g -> {
            Matcher m = g.match("(?:" + VERB + ")?(?:the\\s+)?(square|cube|double|half)\\s+of\\s+(.+)");
            String n = m == null ? null : g.operand(m.group(2), 0);
            if (n == null) {
                return null;
            }
            return g.emit(switch (m.group(1)) {
                case "square" -> n + " times " + n;
                case "cube" -> n + " times " + n + " times " + n;
                case "double" -> n + " times 2";
                default -> n + " divided by 2";
            });
        });
        // add/sum a and b, a plus b
        add(g -> binary(g, "(?:" + VERB + ")?(?:add|sum|the\\s+sum\\s+of)\\s+(.+?)\\s+(?:and|to|with)\\s+(.+)", "plus", false));
        add(g -> binary(g, "(?:" + VERB + ")?(.+?)\\s+plus\\s+(.+)", "plus", false));
        add(g -> binary(g, "(?:" + VERB + ")?(?:multiply|the\\s+product\\s+of)\\s+(.+?)\\s+(?:and|by|with)\\s+(.+)",
                "times", false));
        add(g -> binary(g, "(?:" + VERB + ")?subtract\\s+(.+?)\\s+from\\s+(.+)", "minus", true));
        add(g -> binary(g, "(?:" + VERB + ")?divide\\s+(.+?)\\s+by\\s+(.+)", "divided by", false));
        // count from a to b
        add(g -> {
            Matcher m = g.match("count\\s+from\\s+(.+?)\\s+to\\s+(.+)");
            if (m == null) {
                return null;
            }
            String a = g.operand(m.group(1), 0);
            String b = g.operand(m.group(2), 1);
            if (a == null || b == null) {
                return null;
            }
            return "count i from " + a + " to " + b + "\n  say i\nend";
        });
    }

    private static String binary(Goal g, String regex, String op, boolean swap) {
        Matcher m = g.match(regex);
        if (m == null) {
            return null;
        }
        String a = g.operand(m.group(1), 0);
        String b = g.operand(m.group(2), 1);
        if (a == null || b == null) {
            return null;
        }
        return swap ? g.emit(b + " " + op + " " + a) : g.emit(a + " " + op + " " + b);
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("{", "\\{") + "\"";
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
