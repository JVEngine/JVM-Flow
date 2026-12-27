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

Host interop is disabled by default because it can execute code with the
process's privileges. Run only trusted programs with
`bin/jflow run examples/java_interop.jflow --allow-host-interop` to enable
Java, Go, and service-loaded foreign bridges.

## Key ideas

* **Intents come first.** Declare a goal, its inputs, and optional `require`/`ensure` contracts with `intent ... end`. Plain-English statements such as `let`, `if`, and `for each` describe the implementation; they are also available at the top level.
* **The AI proposes; the compiler decides.** JFlow uses hand-written bodies first, then the **lock file**, then built-in **deterministic rules**, and finally **AI** when enabled for `jflow resolve`. Every proposal is parsed and verified with the same rules as hand-written code. A resolver can receive diagnostics and retry, with up to three attempts. `resolve` records accepted proposals in `<file>.jflow.lock`.
* **Users can adapt what AI produces.** Use `jflow explain` to inspect an intent's implementation. To customize it, copy the steps into the intent body, edit them, and run `jflow check`. Your written body takes precedence over the lock file; you don't need to call a model or change the compiler.
* **Local execution without a model.** `jflow run` interprets the verified program on the device's JVM. With the same JFlow version, source, and lock file, intent resolution does not depend on an AI service. Libraries called by the program have their own runtime requirements.
* **Extend through the JVM.** Trusted programs can call public Java APIs available on the classpath with `use java`, such as `use java "java.util.ArrayList"`. Java overloads are chosen deterministically. `use go "strings"` is also available through a generated Go shim that is built and cached. Host interop must be explicitly enabled.
* **Extensible.** You can plug in new resolvers (`IntentResolver`), new language bridges (`ForeignBridge`, discovered via `ServiceLoader`), new intent rules (`RuleBasedResolver.add`) and new builtins. Bytecode or native backends can be added later behind the same verified IR.

## Getting started

You need Java 17+ and Maven. The Go toolchain is only needed for `use go`.

To try a prebuilt pre-release, download `jflow.jar` from
[GitHub Releases](https://github.com/JVEngine/JVM-Flow/releases) and run
`java -jar jflow.jar version`. Pre-releases are experimental and not
recommended for production use.

To build from source:

```sh
mvn package                 # builds target/jflow.jar and runs the tests
bin/jflow run examples/hello.jflow
bin/jflow run examples/basics.jflow
bin/jflow explain examples/intents.jflow
```

| Command | What it does |
|---|---|
| `jflow run file.jflow [--allow-host-interop]` | compile and run (lock file + deterministic rules only) |
| `jflow check file.jflow [--json] [--allow-host-interop]` | parse, complete intents and verify without running |
| `jflow check-candidate file.jflow name body.jflow [--json] [--allow-host-interop]` | verify a proposed replacement for a named intent without running it or writing files; use `-` for stdin |
| `jflow test-examples file.jflow [--json] [--allow-host-interop]` | execute top-level intent behavior examples and report pass/fail |
| `jflow test-candidate file.jflow name body.jflow [--json] [--allow-host-interop]` | run examples against an unaccepted replacement body; use `-` for stdin |
| `jflow resolve file.jflow [--refresh] [--allow-host-interop]` | complete intents with rules, then AI; verify; write `file.jflow.lock` |
| `jflow explain file.jflow [--json] [--allow-host-interop]` | show each intent and where its implementation came from |
| `jflow version` | print the version |

Pass `--allow-host-interop` to a command only when running trusted source that
uses Java, Go, or service-loaded bridges. The Go bridge never downloads modules;
external Go dependencies must be pinned and preloaded as described below.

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
java -jar target/jflow.jar explain examples/kotlin/mask.jflow --json --allow-host-interop
java -jar target/jflow.jar check-candidate examples/kotlin/mask.jflow mask_digits candidate.jflow --json --allow-host-interop
```

Save only the proposed statements to `candidate.jflow`, or use `-` and pipe UTF-8 into the second command. Inspect the JSON diagnostics, revise the candidate, and run the check again. When satisfied, copy the body into the intent in `mask.jflow` and rerun the Kotlin app to check its behavior. No model account, editor plugin, or tool-specific SDK is required. See the [AI spec](docs/AI_SPEC.md#9-validation-loop) for the JSON fields and exit codes.

## Intent behavior examples

Declare examples at the top level and run them explicitly:

```jflow
intent twice with n: "compute the double of n"
  return n times 2
end
example twice(5) expect 10
```

`jflow test-examples program.jflow --json` verifies the program and reports
each example. An example executes in a fresh interpreter, including all
top-level initialization, before evaluating the expected expression and
calling the named intent. Output from JFlow statements is discarded, and
standard input is empty. Top-level and intent side effects still happen; use
only trusted programs and provide host interop explicitly if needed. This is
not a sandbox or timeout. `run`, `check`, `check-candidate`, and `resolve` do
not execute examples. Expected values are acyclic JFlow data; lists and
records are snapshotted before the call. Tests do not accept or write implementations.
To test a proposed replacement before accepting it, use
`jflow test-candidate program.jflow intent_name candidate.jflow --json`;
all examples run against the temporary replacement and source and lock remain
unchanged. Use a body file (rather than `-`) when the candidate itself must
be supplied independently of stdin.

## External Go modules

For trusted Go modules, use a Go project's `go.mod` and `go.sum`. Add the
dependency with the normal Go tools, commit both files, and explicitly populate
the module cache before running JFlow:

```sh
cd my-go-project
go mod download all
export JFLOW_GO_MODULE="$PWD"
cd ..
bin/jflow --allow-host-interop run program.jflow
```

In the program, use `use go "example.com/library"` and its exported members.
Set `JFLOW_GO_MODULE` to the project directory (relative to the launching
process's working directory, or absolute). An embedding application can
register `new GoBridge(projectDirectory)` explicitly. JFlow copies the two
metadata files into a scratch directory, verifies the cached modules, and
builds with downloads and Go workspace mode disabled. It fails if metadata,
checksums, or cached dependencies are missing or inconsistent. `go mod download`
is a separate, potentially networked operation, and imported code executes
with host privileges. The selected project's own source and `replace`
directives are not supported. Use the same `GOMODCACHE` for preparation and
execution, and pin the Go toolchain for reproducible results.

## External JVM modules, JNI, and firmware

The POSIX launcher accepts JVM startup options **before** the JFlow command.
Paths use the platform's Java path separator (`:` on POSIX); quote paths with
spaces. External paths require `--allow-host-interop` before the command.

```sh
bin/jflow --allow-host-interop --class-path "lib/driver.jar:lib/dependency.jar" run device.jflow
bin/jflow --allow-host-interop --module-path lib/modules --add-modules firmware.driver run device.jflow
bin/jflow --allow-host-interop --class-path lib/driver.jar --native-library-path lib/native --enable-native-access ALL-UNNAMED run device.jflow
```

`--class-path` is repeatable and adds JARs or class directories alongside JFlow.
`--module-path` uses normal JPMS resolution; without `--add-modules`, all modules
on that path are roots. Modules must export the public packages JFlow calls.
`--native-library-path` sets `java.library.path` at JVM startup, so a Java wrapper
can use `System.loadLibrary` and JNI. Native libraries must match the host OS,
architecture, and JNI ABI. `--enable-native-access` forwards the JVM's native
permission setting: use `ALL-UNNAMED` for classpath wrappers or the wrapper's
module name for JPMS. This avoids restricted-native-access warnings or errors
on newer JDKs; omit this option on JDKs that do not support it. These options do not download dependencies.
Set `JFLOW_JAVA` to select a Java executable, including a GraalVM JVM.

For Windows or direct JVM invocation, use the standard Java options instead:

```powershell
java --class-path "target\jflow.jar;lib\driver.jar" "-Djava.library.path=lib\native" --enable-native-access=ALL-UNNAMED io.jflow.cli.Main run device.jflow --allow-host-interop
java --class-path target\jflow.jar --module-path lib\modules --add-modules firmware.driver io.jflow.cli.Main run device.jflow --allow-host-interop
```

Firmware such as a TinyGo application normally stays on the device. Import a
Java serial/USB/network driver or a JNI wrapper, then call that driver's public
API with `use java "your.driver.Class"`. This does not embed TinyGo firmware
in the JVM or use the Go bridge to flash firmware.

## Optional GraalVM native executable

With GraalVM Native Image and its platform C toolchain installed:

```sh
bin/jflow-native-build
bin/jflow --native run examples/hello.jflow
```

The build script packages JFlow and invokes `native-image --no-fallback`.
Set `JFLOW_NATIVE_IMAGE` to select the executable. Add trusted dependencies
**at build time**, and pass additional Native Image options after `--`:

```sh
bin/jflow-native-build --class-path lib/driver.jar -- -H:ConfigurationFileDirectories=native-config
bin/jflow --native --allow-host-interop run device.jflow
```

This builds the interpreter as a native executable, not individual JFlow
programs. GraalVM's closed-world model does not allow adding arbitrary JVM JARs
or modules to the executable at runtime; the launcher rejects runtime JVM path
options in native mode. Java reflection, JNI, and service-provider use require
appropriate GraalVM reachability metadata supplied by the application/library
(for example, collected with the Native Image tracing agent). Arbitrary
`use java` targets are not automatically made available. For general dynamic
plugins or firmware drivers, use JVM mode, including a GraalVM JVM.

## Next steps

The Kotlin demo and JSON repair loop work from PowerShell and Python. The next milestone is to prove the same workflow with two independent AI tools using only the public spec and CLI, then let a developer take over the resulting source and run it offline.

CI runs the Maven suite and Kotlin interop smoke test on Linux and Windows; candidate-check tests verify source and lock files remain unchanged.

1. **Make cross-platform verification repeatable.** Monitor the Linux and Windows CI runs and expand platform coverage as new integration paths are added.
2. **Prove tool portability.** Give each construct a recommended spelling in the AI spec and test canonical examples against the interpreter. Have two AI tools independently inspect, repair, and check `mask_digits` without tool-specific plugins. Have a developer adopt or edit a proposal and rerun the Kotlin app with no model configured.
3. **Check behavior, not just structure.** Expand intent examples and behavior coverage; accepting proposed implementations remains an explicit developer action.
4. **Make library APIs discoverable.** Expose public JVM signatures, conversions, and return types through the CLI so developers and assistants can find real Java and Kotlin APIs. Pin library versions separately from intent bodies. For other languages, build on `ForeignBridge` and the Go adapter with a documented data format and error contract.
5. **Measure offline deployment.** Measure startup time, memory, and package size for a JFlow program with pinned intent bodies on a JVM-equipped device. Use those results to decide whether to add a bytecode backend that packages individual programs as runnable JARs.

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
