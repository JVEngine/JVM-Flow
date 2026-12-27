# JFlow for AI: a specification for turning prompts into `.jflow`

This page is written so that a language model can read it once and produce valid JFlow from a natural-language request. It is the contract between a prompt and the compiler. [LANGUAGE.md](LANGUAGE.md) is the full reference; this page is the short, strict version.

## 1. The task an AI performs

Input: a request in plain language, e.g. *"read names from the user and greet each one, stop on 'quit'"*.

Output: exactly one `.jflow` file, in a single fenced block, and nothing else. The file must pass `jflow check` without edits.

Rules for the output:

1. Use only the constructs in section 3. Do not invent keywords.
2. For a reusable goal, declare an intent with its inputs and any required preconditions and postconditions (section 5). Use ordinary sentences to implement the intent and for top-level setup and output.
3. Give every named function and intent a single, clear purpose.
4. Do not use `jflow resolve`, the lock file, or AI-generated bodies. Write every step yourself, unless the request is explicitly a goal.
5. Keep output small. Add a `#` comment on the first line only when it helps a reader.

## 2. Lexical rules

* One sentence per line. Indentation is optional and is not significant.
* A block is opened by a header line (`if`, `repeat`, `for each`, `count`, `define`, `intent`, `attempt`, `on failure`) and closed by `end`. `otherwise` and `on failure` sit inside their block.
* Comments: `# text` or `// text`.
* Keywords are case-insensitive. Names are case-sensitive.
* Names: letters, digits and `_`, starting with a letter. Use `snake_case`.
* Text: double quotes. `{expr}` inserts a value. Escapes: `\n \t \" \\ \{`.
* Numbers: `42`, `-7`, `3.14`, `1_000_000`.
* Booleans: `true`/`yes`, `false`/`no`. Nothing: `nothing`.

## 3. Grammar, condensed

```
program      := sentence*
sentence     := let | set | increase | decrease | ask | say | add | remove
              | if | repeat | for-each | count | define | intent | attempt
              | return | stop | skip | fail | require | ensure | use | call-statement
let          := "let" NAME ("be" | "=" | "be equal to") expr
set          := "set" NAME "to" expr | NAME "=" expr
set-item     := "set item" expr "of" NAME "to" expr
increase     := "increase" NAME "by" expr          decrease := "decrease" NAME "by" expr
ask          := "ask" expr "into" NAME
say          := ("say" | "print" | "show") expr ("," expr)*
add          := "add" expr "to" NAME               remove := "remove" expr "from" NAME
if           := "if" cond ("then" sentence)?  |  "if" cond NEWLINE block
                ("otherwise if" cond NEWLINE block)* ("otherwise" NEWLINE block)? "end"
              | "if" cond "then" sentence ("otherwise" sentence)?
repeat       := "repeat" expr "times" block "end"
              | ("repeat while" | "while") cond block "end"
              | "repeat until" cond block "end"
for-each     := "for each" NAME "in" expr block "end"
count        := "count" NAME "from" expr "to" expr ("by" expr)? block "end"   # inclusive bounds
define       := "define" NAME ("with" NAME ("and" NAME)*  |  "(" NAME, ... ")")? block "end"
return       := ("return" | "give back") expr
stop         := "stop"          # leave the loop
skip         := "skip"          # next round
fail         := "fail" expr
attempt      := "attempt" block "on failure as" NAME block "end"    # "on error" also works
require      := "require" cond "otherwise" expr
ensure       := "ensure" cond                       # only inside an intent
use          := "use java" ("class")? STRING ("as" NAME)?
              | "use go" ("package")? STRING ("as" NAME)?
intent       := "intent" NAME ("with" NAME ("and" NAME)*)? ":" STRING block "end"
              | "intent" STRING "end"
example      := "example" NAME "(" expr, ... ")" "expect" expr  # top level; named intents only
call         := NAME "(" expr, ... ")"  |  "call" NAME "with" expr "and" expr ...
```

Expressions, in order of increasing binding strength:

| Form | Meaning |
|---|---|
| `a or b`, `a and b`, `not a` | logic (also `\|\|`, `&&`, `!`) |
| `a is b`, `a equals b`, `a is not b` | equality (also `==`, `!=`) |
| `a is greater than b`, `a is less than b`, `a is at least b`, `a is at most b` | comparison (also `<`, `>`, `<=`, `>=`) |
| `a plus b`, `a minus b`, `a joined with b` | addition / text join (also `+`, `-`) |
| `a times b`, `a divided by b`, `a modulo b` | multiplication, division, remainder (also `*`, `/`, `%`) |
| `n is even`, `n is odd`, `xs is empty`, `xs contains x`, `x is in xs` | predicates |
| `item i of xs`, `xs.name`, `item "k" of m` | indexing (positions start at **1**) |
| `length of xs`, `sum of xs` | builtins (see section 6) |
| `f(a, b)` | call |

Conditions must be booleans. JFlow has no truthy values: write `if xs is empty`, never `if xs`.

## 4. Type and semantic rules the AI must respect

* **Numbers:** whole numbers are exact. `7 divided by 2` is `3.5`; `8 divided by 2` is `4`.
* **Lists** are 1-based. `item 0 of xs` is an error.
* **Records** use text keys: `{"name": "Ada"}`.
* **Scope:** variables belong to the enclosing `define` or `intent`. Loops and `if` do not create scope. Do not redeclare a name in the same scope (V003).
* **Return:** `return` is only valid inside `define` or a named `intent` (V001). `stop`/`skip` only inside a loop (V002).
* **Nested intents** are not allowed (V005). `ensure` only inside an intent (V006).
* **Unknown names** are errors (V004). Declare with `let`, `define`, or a parameter before use.
* **Sentences with no effect** are errors (V007), e.g. a bare `x + 1` on its own line. Use `say` or assign it.
* **Arity:** call with exactly the declared number of inputs (V009).
* **Bridges:** only names introduced by `use` are valid (V008).
* **Examples:** top-level `example intent_name(inputs) expect result` declares a behavior check; it is not run during normal execution or structural verification.

## 5. When to use an intent

Use an intent for a goal the program needs to achieve. The goal and contracts describe *what* must hold; the body describes *how*, whether written by a person, a rule, or an AI tool:

```jflow
intent factorial with n: "compute the factorial of n"
  require n is at least 0 otherwise "n must not be negative"
  ensure result is at least 1
  let product be 1
  count i from 2 to n
    set product to product times i
  end
  return product
end
```

Rules for intents, which the AI should follow:

1. Give every parameter in the header and repeat it in the goal text.
2. Put the contract in `require` (inputs) and `ensure` (`result`). These are checked on every run.
3. Write the body yourself when you can. An intent without a body is only accepted when a built-in rule covers its goal (see LANGUAGE.md); otherwise `jflow check` reports I005.
4. If an intent needs a Java or Go library, add `use` at the top and call the library directly from the body. Do not use an intent to guess or regenerate an existing library API.

## 6. Builtins

`length size sum max/maximum min/minimum average uppercase lowercase trim text number round floor ceiling abs sqrt power range sorted reversed keys values split join first last type copy`

## 7. Prompt-to-jflow template

Use this to convert any request. Fill in the steps in order.

1. **Inputs:** list each value the user supplies. Map each to `ask` (interactive), a parameter of `define`, or a `let`.
2. **Outputs:** each `say` or `return`.
3. **Repetition:** `repeat`, `while`, `for each`, `count`. Pick the one that matches the wording: "n times" → `repeat n times`; "each item" → `for each`; "from a to b" → `count`.
4. **Decisions:** "if/when/unless" → `if`; "otherwise/else" → `otherwise`.
5. **Errors:** "must not", "at least", "required" → `require … otherwise "message"`; "try/recover" → `attempt`.
6. **External libraries:** `use java …` or `use go …` at the top. Host interop
   requires explicit `--allow-host-interop`. External Java JARs/modules and JNI
   wrappers are configured using JVM startup paths, not new language syntax;
   on POSIX, place `--class-path`, `--module-path`, `--add-modules`, or
   `--native-library-path` before the CLI command; JNI wrappers may also need
   `--enable-native-access` with their module name or `ALL-UNNAMED` on supported
   JDKs. External Go imports require a selected Go project with pinned go.mod
   and go.sum and a preloaded module cache; JFlow does not download modules. GraalVM
   native executables require external Java dependencies and reflection/JNI
   metadata at image build time.
7. **Reusable goals:** an `intent` with inputs, appropriate `require`/`ensure` contracts, and explicit steps when possible.
8. **Verify:** check each name is declared, each block has `end`, each `return` is inside a function, and each condition is a boolean.

### Worked example

Request: *"Ask for a word. If it is "yes", say agreed, otherwise say unclear. Do this until the user types "quit"."*

```jflow
# agree until quit
let answer be ""
repeat until answer is equal to "quit"
  ask "Say yes, or quit to stop:" into answer
  if answer is equal to "yes" then say "agreed" otherwise say "unclear"
end
```

Note that `ask` always stores **text**. Use `is even`, `is odd` and other number rules only on values that are already numbers (from `let`, arithmetic or `length of`), never directly on `ask` input. The loop body runs at least once when the variable is set before the loop, as shown. If the request says "while", use `repeat while` instead.

### Output format for the AI

````
```jflow
<program>
```
````

Nothing else. If the request cannot be expressed (for example it needs a library that is not available), return a `.jflow` file containing a `#` comment that says what is missing, and no code.

## 8. Checklist before returning code

- [ ] Every block closes with `end`.
- [ ] Every name is declared before use.
- [ ] No `return` outside `define`/intent; no `stop`/`skip` outside loops.
- [ ] No nested intents; `ensure` only in intents.
- [ ] Conditions are booleans (`is empty`, `is even`, `contains`, `== / !=` and so on).
- [ ] Indices start at 1.
- [ ] Each `use` is at the top and matches a real Java class or Go package.

## 9. Validation loop

No editor plugin, model endpoint, or SDK is required. An AI tool or a person can run the same CLI:

1. `jflow explain program.jflow --json` lists the intents, inputs, contracts, and implementation provenance. Read the source file for imports and for bodies marked `written`.
2. Write only the replacement statements (no `intent` header, contracts, or enclosing `end`) and pass them to `jflow check-candidate program.jflow intent_name body.jflow --json`. Use `-` instead of the body path to read UTF-8 from stdin.
3. Repair the body using the diagnostic codes and rerun the check. Candidate validation is structural: it does not execute the program, contact a model, modify the source, or write a lock file.
4. Run `jflow test-candidate program.jflow intent_name body.jflow --json` to test declared examples against the temporary replacement before accepting it. After review, copy the statements into the intent body, then use `jflow check program.jflow --json` and `jflow test-examples program.jflow --json`. Example execution is separate from structural candidate checking: it runs all top-level statements for each example, discards JFlow output, reads empty stdin, and can have side effects. It does not accept or write code.

The JSON response is one UTF-8 object on stdout: `version`, `ok`, `file`, `intents`, and `diagnostics`. An intent has `name`, `line`, `goal`, `inputs`, `requires`, `ensures`, `key`, `status`, `resolver`, `source`, and `diagnostics`. Hand-written bodies are in the source file, so their `source` field is `null`. Diagnostics have `code`, `line`, `column`, `message`, and an optional `hint` (`null` if absent). Parsed candidate statements are attributed to the intent declaration, not inserted into the source. Exit `0` means the operation succeeded (inspection may still list `unresolved` intents); `1` means validation or program input failed; `2` means usage or an unreadable source/body.

For `test-examples --json` and `test-candidate --json`, successful compilation returns `version`, `ok`,
`file`, `examples`, and `diagnostics`. Each example contains `intent`, `line`,
`passed`, `expected`, `actual`, and `diagnostics`. Expected and actual values
are JFlow representations as strings, or `null` when execution fails; errors
carry structured runtime diagnostics. Compilation and empty-example failures
use the normal diagnostic response. Exit 1 indicates any failed example, an
empty example set, or a compile error.
