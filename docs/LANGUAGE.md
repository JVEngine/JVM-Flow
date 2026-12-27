# The JFlow language

A JFlow program is a `.jflow` text file made of **sentences**. Each sentence normally sits on its own line; you can also end one with a full stop. Indentation is for readers only, and blocks close with `end`. Comments start with `#` or `//`. Keywords are case-insensitive.

## Values

| Kind | Examples |
|---|---|
| whole number | `42`, `-7`, `1_000_000` (exact; overflow is an error rather than wrapping around) |
| decimal | `3.14` |
| text | `"Hello, {name}!"`. `{…}` inserts any expression; write `\{` for a literal brace. Escapes: `\n \t \" \\` |
| yes/no | `true`/`yes`, `false`/`no` |
| nothing | `nothing` (or `null`) |
| list | `[1, 2, 3]`, `empty list` |
| record | `{"name": "Ada", "age": 36}`, `empty map` |

`7 divided by 2` is `3.5`, while `8 divided by 2` is the whole number `4`. Conditions must be `true` or `false`, because JFlow has no "truthy" values.

## Variables

```jflow
let total be 0            # also: let total = 0, let total be equal to 0
set total to total plus 5 # also: total = total + 5
increase total by 1
decrease total by 2
ask "What is your name?" into name
```

Variables belong to the function or intent they are created in. Blocks such as `if` and loops do not create a new scope.

## Operators

| Words | Symbols |
|---|---|
| `a plus b`, `a minus b`, `a times b`, `a multiplied by b`, `a divided by b`, `a modulo b` | `+ - * / %` |
| `a joined with b` (text concatenation) | |
| `a is b`, `a equals b`, `a is equal to b`, `a is not b` | `== !=` |
| `a is greater than b`, `a is less than b`, `a is at least b`, `a is at most b`, `… or equal to b` | `< > <= >=` |
| `n is even`, `n is odd`, `xs is empty`, `xs contains x`, `x is in xs` | |
| `a and b`, `a or b`, `not a` | `&& \|\| !` |

## Output

```jflow
say "Hello"                 # also: print, show
say "Total:", total, "items" # values are joined with spaces
```

## Decisions

```jflow
if score is at least 90
  say "excellent"
otherwise if score is at least 50
  say "pass"
otherwise
  say "try again"
end

if n is even then say "even" otherwise say "odd"
```

An inline `if … then` may also continue on the next line with `otherwise <sentence>` or `otherwise if … then <sentence>`.

## Loops

```jflow
repeat 3 times … end
repeat while x is less than 10 … end   # or: while … end
repeat until done … end
for each item in items … end            # lists, records (their keys), text (its characters), Java iterables
count i from 1 to 10 … end              # inclusive
count i from 10 to 0 by -2 … end
stop                                     # leave the loop
skip                                     # next round
```

## Lists and records

```jflow
let xs be [3, 1, 2]
add 4 to xs
remove 1 from xs
say item 1 of xs                 # positions start at 1
set item 2 of xs to 99
let p be {"name": "Ada"}
say p.name, item "name" of p
set item "age" of p to 36
```

## Functions

```jflow
define area with width and height
  return width times height       # or: give back …
end

define fib(n)
  if n is less than 2 then return n
  return fib(n minus 1) plus fib(n minus 2)
end

say area(3, 4), call area with 3 and 4, fib(10)
say length of xs                   # 'name of x' calls a one-input function
```

## Intents

An intent states a goal in human language. A **named** intent behaves like a function and gives back its result with `return`. An **anonymous** intent runs where it is written.

```jflow
intent factorial with n: "compute the factorial of n"
  require n is at least 0 otherwise "n must not be negative"
  ensure result is at least 1      # 'result' is the value given back
end

intent "greet the world" end      # one-line form

intent fizzbuzz with limit: "print fizz buzz up to limit"
  count i from 1 to limit         # a written body is always used as-is
    …
  end
end
```

How a body is found when you don't write one:

1. **Lock file** (`program.jflow.lock`): code that was accepted earlier. Commit it.
2. **Rules**: deterministic patterns built into the compiler, for example *say/print …*, *greet X*, *factorial of n*, *n-th fibonacci number*, *is n prime*, *n is even/odd*, *sum/average/largest/smallest/length of xs*, *sort/reverse xs [in descending order]*, *square/cube/double/half of n*, *add/multiply/subtract/divide*, *count from a to b*.
3. **AI**, only in `jflow resolve`. The model's proposal must parse and pass the verifier. If it does not, the diagnostics are sent back to the model for up to 3 attempts. Accepted code goes into the lock file.

Generated code may not contain `use`, `define`, `intent` or `example`. Contracts are checked every time the intent runs. Use `jflow explain file.jflow` to see the code behind every intent.

### Behavior examples

At the top level, declare examples of named intents with expected results:

```jflow
example factorial(5) expect 120
example factorial(0) expect 1
```

Run them with `jflow test-examples program.jflow [--json]`. Each example gets
a fresh interpreter and runs all top-level statements first; expected
expressions are evaluated before the call and compared using JFlow equality.
Expected values must be acyclic JFlow data (numbers, text, booleans, nothing,
lists, or records); lists and records are snapshotted before the call.
JFlow output is discarded and standard input is empty. Side effects still
occur, including host calls when explicitly enabled. The command is not a
sandbox and cannot stop a nonterminating program. Empty example sets and
failing examples return exit code 1. Examples are not executed by `run`,
`check`, `check-candidate`, or `resolve`, and this command does not write
source or lock files.
`jflow test-candidate program.jflow intent_name body.jflow [--json]` runs
all examples with a structurally verified temporary replacement for the named
intent. Use `-` for the body to read it from stdin. It also never writes the
source or lock file; adopting a passing candidate is an explicit action.

## Errors and contracts

```jflow
require amount is greater than 0 otherwise "amount must be positive"
fail "something went wrong"

attempt
  …
on failure as problem              # also: on error
  say "recovered:", problem
end
```

Errors are reported as `file:line: error[CODE]: message` with a `hint:` line. The codes are:

* `L…`: lexical errors.
* `P…`: grammar errors.
* `V…`: verifier errors:
  * V001 `return` outside a function
  * V002 `stop`/`skip` outside a loop
  * V003 duplicate name
  * V004 unknown name (with "did you mean")
  * V005 nested intent
  * V006 `ensure` outside an intent
  * V007 a sentence with no effect
  * V008 unknown bridge
  * V009 wrong number of inputs
  * V010 example is nested or does not call a named intent
* `I…`: intent resolution errors.
* `E001`: no behavior examples to run.
* `R…`: runtime errors.

## Using Java and Go

```jflow
use java "java.util.ArrayList"               # binds ArrayList
use java class "java.time.LocalDate" as Date
let xs be new ArrayList()
xs.add("a")
say Date.of(2024, 2, 29).getDayOfWeek(), Math.max(1, 2)

use go "strings"                             # binds strings
use go package "math" as m
say strings.ToUpper("go"), m.Sqrt(2), m.Pi
```

Host interop is disabled by default because bridge calls execute code with the
current process's privileges. For trusted source, pass `--allow-host-interop`
to the CLI or explicitly enable bridges when embedding JFlow. This is not a
sandbox; do not enable it for untrusted source.

The POSIX launcher accepts `--class-path`, `--module-path`, `--add-modules`,
`--native-library-path`, and `--enable-native-access` before the command, together with
`--allow-host-interop`. These are JVM startup settings, not JFlow syntax:
they add local JARs/classes, exported JPMS modules, and JNI library directories.
Firmware integrations can import a Java driver or JNI wrapper using the same
`use java` syntax. See the README for direct JVM/Windows commands and the
optional GraalVM native build, whose dependencies must be included at build time.

* **Java**: you can use static fields and methods, constructors (`new T(…)` or `new T with a and b`), instance methods, and properties (`obj.name` reads a public field, `name()`, `getName()` or `isName()`). Numbers convert to the closest parameter type. Overload choice is deterministic: the lowest conversion cost wins, and ties are broken alphabetically by signature. Java exceptions become JFlow failures that `attempt` can catch.
* **Go**: you can call exported functions and read exported variables/constants. Values travel as JSON (numbers, text, booleans, lists, maps). A function that returns `(value, error)` gives back `value` or fails with the error. Set `JFLOW_GO` to choose the `go` binary. External dependencies require `JFLOW_GO_MODULE` pointing to a Go project with pinned `go.mod` and `go.sum`; preload its dependencies with `go mod download all` separately. JFlow verifies and builds only from the local cache, never downloading modules. Replace directives and imports from the selected project's own source are unsupported. See the README for setup.

## Builtins

`length size sum max/maximum min/minimum average uppercase lowercase trim text number round floor ceiling abs sqrt power range sorted reversed keys values split join first last type copy`
