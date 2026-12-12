# JVM-Flow (JFlow)

## Build and test

Use JDK 17+ and Maven from the repository root. Go is required only for Go interop; its JUnit test skips if the Go executable is unavailable (`JFLOW_GO` overrides `go`).

| Task | Command |
| --- | --- |
| Build the executable JAR and run the tests | `mvn package` |
| Build the JAR without running tests | `mvn -DskipTests package` |
| Run the JUnit 5 suite | `mvn test` |
| Run one test class | `mvn "-Dtest=LanguageTest" test` |
| Run one test method | `mvn "-Dtest=LanguageTest#variablesAndArithmetic" test` |
| Check a JFlow program without executing it (PowerShell, after packaging) | `java -jar target\jflow.jar check examples\hello.jflow` |

On POSIX shells, `bin/jflow` wraps `java -jar` and builds the JAR if it is missing; rerun `mvn package` after changing Java sources.

On Windows, `IntentEngineTest` and `InteropTest` have existing LF-versus-CRLF output assertion failures. `TestSupport` already normalizes CRLF for language tests.

## Architecture

- `io.jflow.JFlow` is the shared entry point for the CLI (`io.jflow.cli.Main`), tests, and embedders. The lexer and recursive-descent parser produce the `Program`/`Stmt`/`Expr` AST, which is also the intent IR. `IntentEngine` fills missing bodies, `Verifier` checks the completed program, and `Interpreter` defines execution semantics and checks intent contracts at runtime.
- Intent bodies come from hand-written steps, a matching `.jflow.lock` entry, deterministic rules, then an optional OpenAI-compatible resolver. `run`, `check`, and `explain` never call the model; only `resolve` can use it (`JFLOW_AI_URL`, `JFLOW_AI_KEY`, `JFLOW_AI_MODEL`) or persist accepted bodies. `explain` uses completion reports without final verification so it can show unresolved intents.
- `Bridges` is shared by verification and execution. Java interop selects overloads deterministically; Go interop builds and caches shims. Register new `ForeignBridge` implementations through `ServiceLoader` (`META-INF/services/io.jflow.interop.ForeignBridge`) and add builtins in `runtime/Builtins`.

## Repository conventions

- Preserve reproducibility: lock keys include the intent name, inputs, normalized goal, and contract text. Commit `.jflow.lock` files when a program relies on pinned bodies. An invalid matching entry is reported as `I003` in normal compilation, not silently regenerated. `resolve --refresh` ignores existing entries.
- Resolver proposals are JFlow statement bodies, not whole programs. Parse and verify them in the surrounding program, reject `use`, `define`, and nested `intent` even inside blocks, and pass diagnostics back on rejection (up to three attempts per resolver). Add deterministic patterns in `RuleBasedResolver`; use `IntentResolver` for a new strategy and set `deterministic()` to reflect whether normal compilation may invoke it.
- `LanguageTest` and `DiagnosticsTest` use `TestSupport` with `JFlow.offline().runToString` to exercise the full pipeline. Assert output or structured diagnostic codes rather than only testing parser internals or matching prose. Exercise CLI behavior in `MainTest` and intent resolution in `IntentEngineTest` without a live model.
- Use [the language reference](../docs/LANGUAGE.md) for syntax and behavior and [the AI spec](../docs/AI_SPEC.md) when generating `.jflow` programs. Prefer explicit steps unless intent completion is part of the request; validate examples with `jflow check`. See [the architecture guide](../docs/ARCHITECTURE.md) for extension points.

## Agent workflow

- Run routine repository inspection, Maven builds and tests, and local `jflow check` commands directly without pausing for confirmation unless approval is required.
- For a language change, trace the affected construct from `Parser` and the AST through `Verifier` and `Interpreter`. Check `IntentEngine` too if it changes what a proposed body may contain. Update `docs/LANGUAGE.md` and `docs/AI_SPEC.md` if user-facing syntax or semantics change.
- To investigate an intent, start with `jflow explain` to see whether it is written, locked, resolved, or unresolved, then use `jflow check` for final verification. Prefer offline tests or an injected `IntentResolver` for reproduction. Use `jflow resolve` only when generating or updating a lock file is part of the task; it can write accepted bodies before reporting remaining errors and may send intent context to the configured endpoint.
