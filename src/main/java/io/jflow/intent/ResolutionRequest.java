package io.jflow.intent;

import io.jflow.ast.Stmt;
import io.jflow.diag.Diagnostic;

import java.util.List;
import java.util.Set;

/**
 * Everything a resolver needs to know about one intent.
 *
 * @param intent         the declaration (name, parameters, goal, contracts)
 * @param knownNames     names visible to the body (parameters, globals, builtins)
 * @param previousSource the previous rejected proposal, when repairing
 * @param problems       why the previous proposal was rejected, when repairing
 */
public record ResolutionRequest(Stmt.Intent intent, Set<String> knownNames, String previousSource,
                                List<Diagnostic> problems) {

    public ResolutionRequest {
        knownNames = Set.copyOf(knownNames);
        problems = List.copyOf(problems);
    }

    public static ResolutionRequest initial(Stmt.Intent intent, Set<String> knownNames) {
        return new ResolutionRequest(intent, knownNames, null, List.of());
    }

    public ResolutionRequest repair(String rejected, List<Diagnostic> why) {
        return new ResolutionRequest(intent, knownNames, rejected, why);
    }

    public boolean isRepair() {
        return previousSource != null;
    }

    /** The goal in canonical form: lower case, single spaces, no trailing punctuation. */
    public String normalizedGoal() {
        return normalize(intent.goal());
    }

    static String normalize(String goal) {
        String g = goal.trim().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
        while (!g.isEmpty() && ".!?;".indexOf(g.charAt(g.length() - 1)) >= 0) {
            g = g.substring(0, g.length() - 1).trim();
        }
        return g;
    }
}
