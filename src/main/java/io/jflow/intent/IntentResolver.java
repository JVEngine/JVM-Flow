package io.jflow.intent;

import java.util.Optional;

/**
 * Something that can turn an intent's human goal into JFlow statements.
 *
 * <p>Resolvers only <em>propose</em> code. The {@link IntentEngine} parses and
 * verifies every proposal with the same rules as hand-written code and only
 * then accepts it. Built-ins are {@link RuleBasedResolver} (deterministic) and
 * {@link LlmResolver} (generative, only used by {@code jflow resolve}). New
 * resolvers can be added by implementing this interface.
 */
public interface IntentResolver {

    /** Short identifier stored as provenance in the lockfile. */
    String name();

    /**
     * Deterministic resolvers always give the same answer for the same request
     * and may be used during a normal build or run. Generative resolvers (AI)
     * are only consulted by {@code jflow resolve}, whose output is then locked.
     */
    boolean deterministic();

    /** Proposes a body (JFlow source), or empty when the resolver has no idea. */
    Optional<String> propose(ResolutionRequest request);
}
