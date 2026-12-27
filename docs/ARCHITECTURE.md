# JFlow architecture

The design follows the "AI-intent compiler" plan in [smaruf/python-ai-course `ai-trainer-task` 002–008](https://github.com/smaruf/python-ai-course/tree/main/ai-trainer-task). The central rule is that **AI proposes and the compiler decides.** Builds are deterministic. Every piece of code, whether a person or a model wrote it, passes the same verifier, and the reference interpreter defines what a program means.

```
 .jflow source
      │  Lexer (lexer/)        sentences, strings, numbers, symbols
      ▼
 Parser (parser/)              English-like grammar ─► AST / intent IR (ast/)
      │
      ▼
 IntentEngine (intent/)        for every intent without a body:
      │   1. LockFile          <file>.jflow.lock (accepted code, committed)
      │   2. RuleBasedResolver deterministic goal patterns
      │   3. LlmResolver       only in `jflow resolve`; OpenAI-compatible API
      │   each proposal ─► parse ─► forbid use/define/intent ─► Verifier
      │   rejected? diagnostics ─► back to the resolver (≤ 3 attempts)
      ▼
 Verifier (semantic/)          V001–V009 structured diagnostics
      ▼
 Interpreter (runtime/)        reference semantics; contracts checked at run time
      │
      └─ ForeignBridge (interop/)   java: reflection + MethodHandles
                                    go:   generated reflect shim, built & cached
```

`io.jflow.JFlow` ties the stages together for the CLI (`io.jflow.cli.Main`), the tests and embedders.

## Packages

| Package | Responsibility |
|---|---|
| `lexer` | Tokens. A newline (or `.` followed by a non-letter) ends a sentence. Newlines inside `() [] {}` are ignored. |
| `parser` | Recursive-descent parser for statements and expressions, with friendly `P…` diagnostics. |
| `ast` | Sealed records `Stmt`/`Expr` plus `Program`. `Stmt.Intent` carries name, inputs, goal, `require`/`ensure` contracts and the body. This is the intent IR. |
| `semantic` | `Verifier`: scope and name checks, control-flow placement, arity, bridges. |
| `intent` | `IntentEngine`, `IntentResolver` SPI, `RuleBasedResolver`, `LlmResolver`, `LockFile`, `ResolutionRequest`. |
| `runtime` | `Interpreter`, `Values` (exact integer arithmetic, formatting), `Builtins`, `Environment`. |
| `interop` | `ForeignBridge` SPI, `Bridges` registry, `JavaBridge`, `GoBridge`. |
| `diag` | `Diagnostic` (code, line, column, message, hint) and `JFlowException`. |
| `util` | A small JSON reader and writer (the compiler has no runtime dependencies). |

## Determinism guarantees

* `jflow run` and `jflow check` only use the lock file and deterministic resolvers. They do not download dependencies or contact a model; trusted foreign code can itself use the network.
* Lock entries are keyed by `sha256(name, inputs, normalised goal, contract text)`. If you edit an intent, its old entry no longer matches. A locked body that stops compiling is reported (`I003`) instead of being silently regenerated.
* AI requests use `temperature: 0`. Whatever comes back is only trusted after verification, and is pinned in the lock file.
* Java overload resolution is cost-based with an alphabetical tie-break, so the same call always selects the same method.
* Go shims are content-addressed (`$JFLOW_CACHE/go`, else `$XDG_CACHE_HOME/jflow/go`, else `~/.cache/jflow/go`, then `/<hash>`); the key covers the package/member, toolchain environment and pinned Go metadata. External imports require `JFLOW_GO_MODULE` or an explicitly configured bridge, `go.mod`, `go.sum`, and preloaded module cache. Before reusing a shim, the bridge verifies the module cache and checks package checksums offline. Builds disable workspace mode and downloads; `replace` directives and project-local source imports are unsupported. The shim cache is private (0700) and must be owned by the current user. Binaries are built in a scratch directory and moved into place atomically. Builds and calls are bounded by a timeout.

## Extension points

* **New intent strategies:** implement `IntentResolver` (`deterministic()` decides whether it may run during normal builds) and pass it to `new JFlow(bridges, resolvers)`.
* **New goal patterns:** call `new RuleBasedResolver().add(goal -> …)`. A rule receives the normalised goal and helpers (`match`, `operand`, `expression`, `emit`).
* **New languages:** implement `ForeignBridge` (for example Kotlin, Python, WASM or a REST service) and list it in `META-INF/services/io.jflow.interop.ForeignBridge`. It then becomes available as `use <language> "…"`.
* **New builtins:** add them to `runtime/Builtins`.
* **New backends:** a compiler to JVM bytecode (ASM, design doc 007) or to native code can consume the same verified `Program`. The interpreter serves as the test oracle.

## Deployment modes

`bin/jflow` forwards external classpath, JPMS module-path/root-module, and JNI
library-path/native-access options to Java before starting `io.jflow.cli.Main`. External paths
require explicit host-interop permission. Libraries use standard JVM class
loading and module exports; no custom downloader or native ABI is introduced.
Service-loaded bridges are discovered only with host interop enabled.

`bin/jflow-native-build` optionally builds the interpreter using a locally
installed GraalVM Native Image toolchain. Dependencies and reachability metadata
must be supplied at image build time; `bin/jflow --native` rejects JVM path
options because a native executable cannot dynamically add JVM modules.
This deployment option is separate from the planned program-compilation backend.

## Roadmap

1. A JVM bytecode backend (ASM) producing runnable `.jar`s, cross-checked against the interpreter.
2. Static types inferred from usage and contracts, plus richer verifier rules (contract consistency, unreachable code).
3. Expand intent examples and explicit acceptance workflows for AI proposals.
4. Modules (`use jflow "lib/x.jflow"`), records/classes, and a package manager.
5. A Language Server (diagnostics, hover showing the locked code of an intent, "resolve intent" code action).
6. More bridges, such as Python and Kotlin.
