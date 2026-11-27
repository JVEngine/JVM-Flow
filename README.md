# JVM-Flow

**JFlow** is an intent-based programming language on the JVM with AI-assisted coding.
You write programs as plain-English sentences, and you can describe *what* you want as an **intent**. The compiler works out *how*, and it always checks the result first.

```jflow
# hello.jflow
let name be "World"
say "Hello, {name}!"

intent factorial with n: "compute the factorial of n"
  require n is at least 0
  ensure result is at least 1
end

say "5! is", factorial(5)

use java "java.time.LocalDate"
say "Today is", LocalDate.now()
```

## Key ideas

* **Plain-English programming.** JFlow has variables, arithmetic, text, lists, records, decisions, loops, functions, recursion, error handling, input and output, all written as sentences (`let`, `say`, `if … otherwise`, `for each`, `count i from 1 to 10`, `define`, `attempt … on failure`).
* **Intents.** `intent [name with inputs:] "goal" … end` declares a goal plus optional `require`/`ensure` contracts. You can write the steps yourself, or leave the body empty so the compiler completes it.
* **The AI proposes; the compiler decides.** An intent body comes from, in order: your own code, then the **lock file**, then the built-in **deterministic rules**, then **AI**, which runs only when you call `jflow resolve`. Every proposal is parsed and verified with the same rules as hand-written code. A rejected proposal goes back to the model together with the diagnostics, for up to 3 repair rounds. Accepted code is written to `<file>.jflow.lock`.
* **Deterministic builds.** `jflow run` never calls a model. The same source plus the same lock file always gives the same program.
* **Use any Java or Go package.** `use java "java.util.ArrayList"` and `use go "strings"`. Java overloads are chosen deterministically. Go packages are called through a small generated Go program that is built once and cached.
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
| `jflow check file.jflow` | parse, complete intents and verify without running |
| `jflow resolve file.jflow [--refresh]` | complete intents with rules, then AI; verify; write `file.jflow.lock` |
| `jflow explain file.jflow` | show each intent, where its code came from, and the code |
| `jflow version` | print the version |

To enable AI for `resolve`, set the following variables (any OpenAI-compatible endpoint works, including local servers):

```sh
export JFLOW_AI_URL=https://api.openai.com/v1
export JFLOW_AI_KEY=...            # optional for local servers
export JFLOW_AI_MODEL=gpt-4o-mini  # default
```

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
