# JVM-Flow

**JFlow** is an intent-first programming language for the JVM. An intent describes what the program should do, which inputs it takes, and what must be true before and after it runs. You can write the implementation yourself or let deterministic rules or an AI resolver propose it. JFlow verifies the implementation before running it.

The design takes a cue from C: keep the language core small and give programmers direct access to the platform's libraries. AI helps author and resolve intents; the device runs the resulting code on its JVM without needing a model.

```jflow
use java "java.time.LocalDate"

intent factorial with n: "compute the factorial of n"
  require n is at least 0
  ensure result is at least 1
end

say "5! is", factorial(5)
say "Today is", LocalDate.now()
```

## Key ideas

* **Intents come first.** Declare a goal, its inputs, and optional `require`/`ensure` contracts with `intent ... end`. Plain-English statements such as `let`, `if`, and `for each` describe the implementation; they are also available at the top level.
* **The AI proposes; the compiler decides.** JFlow uses hand-written bodies first, then the **lock file**, then built-in **deterministic rules**, and finally **AI** when enabled for `jflow resolve`. Every proposal is parsed and verified with the same rules as hand-written code. A resolver can receive diagnostics and retry, with up to three attempts. `resolve` records accepted proposals in `<file>.jflow.lock`.
* **Users can adapt what AI produces.** Use `jflow explain` to inspect an intent's implementation. To customize it, copy the steps into the intent body, edit them, and run `jflow check`. Your written body takes precedence over the lock file; you don't need to call a model or change the compiler.
* **Local execution without a model.** `jflow run` interprets the verified program on the device's JVM. With the same JFlow version, source, and lock file, intent resolution does not depend on an AI service. Libraries called by the program have their own runtime requirements.
* **Extend through the JVM.** Call public Java APIs available on the classpath with `use java`, such as `use java "java.util.ArrayList"`. Java overloads are chosen deterministically. `use go "strings"` is also available through a generated Go shim that is built and cached.
* **Extensible.** You can plug in new resolvers (`IntentResolver`), new language bridges (`ForeignBridge`, discovered via `ServiceLoader`), new intent rules (`RuleBasedResolver.add`) and new builtins. Bytecode or native backends can be added later behind the same verified IR.

## Getting started

You need Java 17+ and Maven. The Go toolchain is only needed for `use go`.

```sh
mvn package                 # builds target/jflow.jar and runs the tests
bin/jflow run examples/hello.jflow
bin/jflow run examples/basics.jflow
bin/jflow explain examples/intents.jflow
```

| Command | What it does |
|---|---|
| `jflow run file.jflow` | compile and run (lock file + deterministic rules only) |
| `jflow check file.jflow [--json]` | parse, complete intents and verify without running |
| `jflow check-candidate file.jflow name body.jflow [--json]` | verify a proposed replacement for a named intent without running it or writing files; use `-` for stdin |
| `jflow resolve file.jflow [--refresh]` | complete intents with rules, then AI; verify; write `file.jflow.lock` |
| `jflow explain file.jflow [--json]` | show each intent and where its implementation came from |
| `jflow version` | print the version |

To enable AI for `resolve`, set the following variables (any OpenAI-compatible endpoint works, including local servers):

```sh
export JFLOW_AI_URL=https://api.openai.com/v1
export JFLOW_AI_KEY=...            # optional for local servers
export JFLOW_AI_MODEL=gpt-4o-mini  # default
```

## Kotlin and AI-tool quickstart

The [Kotlin example](examples/kotlin/Main.kt) compiles a JFlow program and calls its `mask_digits` intent through `JFlow.callIntent`. The intent calls Kotlin's `Regex` library through `use java`; its initial body is pinned in the [example lock file](examples/kotlin/mask.jflow.lock). Java callers use the same API. Each call initializes a fresh interpreter and runs top-level statements before invoking the named intent.

From the repository root, with `kotlinc` on your path:

```sh
mvn -DskipTests package
kotlinc examples/kotlin/Main.kt -classpath target/jflow.jar -jvm-target 17 -include-runtime -d target/kotlin-demo.jar
java -cp "target/kotlin-demo.jar:target/jflow.jar" MainKt
```

On Windows, use `java -cp "target\kotlin-demo.jar;target\jflow.jar" MainKt`. The app checks two inputs and prints `Ref ****`. Set the classpath similarly for an app's own Java or Kotlin libraries; use the fully qualified public JVM class name in `use java`.

Any console or AI assistant that can run a command can use the same workflow:

```sh
java -jar target/jflow.jar explain examples/kotlin/mask.jflow --json
java -jar target/jflow.jar check-candidate examples/kotlin/mask.jflow mask_digits candidate.jflow --json
```

Save only the proposed statements to `candidate.jflow`, or use `-` and pipe UTF-8 into the second command. Inspect the JSON diagnostics, revise the candidate, and run the check again. When satisfied, copy the body into the intent in `mask.jflow` and rerun the Kotlin app to check its behavior. No model account, editor plugin, or tool-specific SDK is required. See the [AI spec](docs/AI_SPEC.md#9-validation-loop) for the JSON fields and exit codes.

## Planned improvements

* **One language spec for any AI tool.** Give each construct a recommended spelling and test canonical examples against the interpreter. Keep the spec, `.jflow` sources, and lock files independent of any editor, assistant, or model provider.
* **Behavior checks for intents.** Add declared examples with expected results so tools can validate behavior in addition to parsing and verifying candidate bodies.
* **Discoverable JVM APIs.** Give bridges a way to describe public call signatures, conversions, and return types. Expose this through the CLI so developers and AI can find real APIs, and let `check` verify calls where feasible. Pin library versions separately from intent bodies.
* **One extension contract.** Keep Java and Kotlin in-process on the JVM. For other established languages, build on `ForeignBridge` and the Go adapter with a documented data format and error contract. Add bridges when a real application needs one.
* **Measured on-device deployment.** Document offline JVM deployment with pinned intent bodies and measure startup time, memory, and package size. Use those results to decide when to add a JVM bytecode backend that packages individual programs as runnable JARs.

## Documentation

* [docs/LANGUAGE.md](docs/LANGUAGE.md) is the language guide and reference.
* [docs/AI_SPEC.md](docs/AI_SPEC.md) is a self-contained spec for AI models that turn a prompt into `.jflow`.
* [docs/GFLOW.md](docs/GFLOW.md) is the design for GFlow, the Go-based edition of JFlow (planned, not implemented).
* [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) covers the compiler pipeline, the intent engine, interop, extension points and the roadmap.
* [examples/](examples) contains runnable programs.

## Syntax highlighting on GitHub

GitHub does not recognize `*.jflow` yet, so `.jflow` files are shown as plain text. Adding JFlow to [github-linguist/linguist](https://github.com/github-linguist/linguist) requires:

1. An entry in `lib/linguist/languages.yml` with `extensions: [".jflow"]`, a unique `language_id`, and `tm_scope`/`ace_mode`.
2. A TextMate grammar registered in `grammars.yml`.
3. Sample files under `samples/JFlow/`.
4. Enough public usage to meet Linguist's popularity threshold.

Until then, this repo can map the extension to an existing language with a `.gitattributes` file:

```
*.jflow linguist-language=Java
```

## License

See [LICENSE](LICENSE).
