# GFlow: the Go-based JFlow

> Status: design only. Nothing in this document is implemented yet.

GFlow keeps the JFlow language (intent-first, human-readable, same file layout and `.jflow` source) and changes the back end: programs compile to a native Go binary and use Go's runtime and packages directly. JFlow is the JVM edition; GFlow is the Go edition. Both are described by `docs/AI_SPEC.md`, so one prompt-to-code flow works for either.

## 1. Goals

* Same surface language. A program valid for JFlow is valid for GFlow unless it uses a Java-only feature (see section 6).
* Native, single-binary output. `gflow build app.gflow` writes one executable with no runtime to install.
* Use Go's strengths: goroutines, channels, `select`, interfaces, `context`, the module system, and the standard library.
* Deterministic behavior. Intents resolve through the same lock-file model as JFlow, so a built program never calls an AI model.

## 2. File and command model

| Item | JFlow | GFlow |
|---|---|---|
| Source extension | `.jflow` | `.gflow` |
| Lock file | `<name>.jflow.lock` | `<name>.gflow.lock` |
| Check | `jflow check` | `gflow check` |
| Run | `jflow run` | `gflow run` (build to a temp dir, then exec) |
| Build | (none, interpreted) | `gflow build` to an executable |
| Resolve intents | `jflow resolve` (AI, one time) | `gflow resolve` (AI, one time) |

`gflow resolve` writes the lock file. `build` and `run` read the lock file and never call an AI model.

## 3. Mapping from JFlow to Go

| JFlow construct | Go output |
|---|---|
| `define f with a and b` | `func f(a, b T) R` with types inferred from the verifier |
| numbers | `int64` when whole, `float64` otherwise (exactness rules stay as in JFlow) |
| text | `string` |
| list | `[]T` (1-based in source, converted to 0-based in output) |
| record | `map[string]any`, or a generated `struct` when the shape is known |
| `if`, `repeat`, `for each` | `if`, `for`, `for range` |
| `attempt … on failure` | `defer`/`recover` for panics, and `error` returns for normal failures |
| `intent` with a body | a Go function in the generated package |
| `intent` resolved by rule | the rule's Go implementation from the standard GFlow rule set |

A JFlow `failure` becomes a Go `error` value. Calls that can fail return `(T, error)`. The language keeps its `attempt` syntax, so users do not write `if err != nil`.

## 4. Concurrency (new in GFlow)

GFlow adds a small set of sentences that map to goroutines and channels. These are additions only; a JFlow program does not need them.

* `run f with x in background` starts a goroutine and returns a handle.
* `wait for h into result` blocks until the handle finishes.
* `send v to ch` and `receive x from ch` use channels.
* `for each x arriving on ch … end` loops over a channel until it closes.
* `within 5 seconds … end` wraps the block in a `context` with a deadline.

All concurrency is structured. A block that starts goroutines waits for them before it ends, so no goroutine leaks.

## 5. Packages and interop

* `use go package "net/http"` imports a standard-library or module package. The `use` line is required, as in JFlow.
* Exported Go functions, methods, and struct fields are called with the same dot and `with` syntax as Java in JFlow.
* Go interfaces map to JFlow "anything that has these methods". A value satisfies a Go interface if its methods match, and the verifier checks this at build time.
* Go modules are declared in the lock file with their version and hash. `gflow resolve` may add a module, and `build` refuses a module that is not in the lock file.
* Calls to Go functions that return `error` are mapped to `attempt` automatically.

Go's package model is simpler than the JVM's class loading, so the GFlow interop rules are shorter: there is no classpath, no overload resolution, and no reflection. Each Go identifier has one name and one signature.

## 6. Differences from JFlow

* No Java interop. `use java …` is a verifier error in GFlow (`V010`, reserved).
* `attempt` catches Go panics and `error` values. It does not catch Java exceptions.
* Concurrency sentences (section 4) exist only in GFlow.
* Startup is faster and output is one static binary. JFlow interprets the AST at runtime.

## 7. Intent resolution

Intent handling is the same as JFlow:

1. A lock entry is used when present.
2. Otherwise a built-in rule resolves the intent.
3. `gflow resolve` may ask an AI model (`GFLOW_AI_URL`, `GFLOW_AI_KEY`, `GFLOW_AI_MODEL`). The result is verified and locked. Unresolved intents fail `build` with `I005`.

The lock stores the generated Go source for each intent. Because the generated code is saved, a rebuild is reproducible and does not depend on the model.

## 8. Architecture (planned)

* **Front end:** the JFlow lexer and parser, reused as-is. The grammar is shared, so the AST and verifier are shared too.
* **Verifier:** the JFlow rules, plus the GFlow rules for channels, `error` returns, and Go types.
* **Code generator:** writes Go source to a temporary module, runs `go build`, and removes the temporary module unless `--keep` is given.
* **Runtime:** nothing beyond the Go standard library. The generated program imports only the packages it uses.
* **Language:** Go 1.22 or newer, with no third-party dependencies in the compiler.

Writing the compiler in Go means `gflow` is one binary, and the Go toolchain is the only external tool needed to build programs.

## 9. Minimum first step

1. Reuse the JFlow front end and verifier as a library, or copy the grammar into a Go package.
2. Generate Go for the `say`, `let`, `if`, `repeat`, `define`, and `ask` subset. Check the output by building and comparing it with `bin/jflow run` on the same file.
3. Add `use go package` and `attempt`.
4. Add the concurrency sentences.
5. Add intent resolution and the lock file, reusing the JFlow design.

Each step needs its own tests, using the same example files in `examples/` so GFlow and JFlow output can be compared.

## 10. Open questions

* Whether `gflow run` should keep the generated source by default (proposed: no).
* Whether records should always map to `struct` for performance (proposed: only when the shape is known at build time).
* Whether the `GFLOW_AI_*` variables should share names with `JFLOW_AI_*` (proposed: yes, with a `GFLOW_` prefix that overrides it).
