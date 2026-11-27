package io.jflow;

import org.junit.jupiter.api.Test;

import static io.jflow.TestSupport.run;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LanguageTest {

    @Test
    void variablesAndArithmetic() {
        assertEquals("14 2 48 3 2\n", run("""
                let a be 12
                let b = 2
                increase a by 2
                say a, a minus 12, a plus 10 times b plus a, 6 divided by b, a modulo 4
                """));
    }

    @Test
    void divisionKeepsWholeNumbersExact() {
        assertEquals("3.5 4 0\n", run("say 7 divided by 2, 8 / 2, -7 modulo 3 minus 2"));
    }

    @Test
    void textInterpolationAndJoining() {
        assertEquals("Hi Ada, 2 + 3 = 5 {literal}\n", run("""
                let who be "Ada"
                say "Hi {who}, 2 + 3 = {2 plus 3}" joined with " \\{literal}"
                """));
    }

    @Test
    void conditionsBlockAndInline() {
        assertEquals("medium\nodd\nyes\n", run("""
                let x be 15
                if x is greater than 20
                  say "big"
                otherwise if x is at least 10
                  say "medium"
                otherwise
                  say "small"
                end
                if x is even then say "even" otherwise say "odd"
                if x is not 3 and not (x is less than 0) then say "yes"
                """));
    }

    @Test
    void inlineIfChainAcrossLines() {
        assertEquals("Fizz\nBuzz\n7\n", run("""
                for each i in [9, 10, 7]
                  if i modulo 3 is 0 then say "Fizz"
                  otherwise if i modulo 5 is 0 then say "Buzz"
                  otherwise say i
                end
                """));
    }

    @Test
    void loops() {
        assertEquals("1 3 5\n3\n6\n10 7 4\n", run("""
                let odds be empty list
                count i from 1 to 6
                  if i is even then skip
                  add i to odds
                end
                say join(odds, " ")
                let n be 0
                repeat 3 times
                  increase n by 1
                end
                say n
                while true
                  increase n by 1
                  if n is 6 then stop
                end
                say n
                let out be []
                count k from 10 to 4 by -3
                  add k to out
                end
                say join(out, " ")
                """));
    }

    @Test
    void listsAndRecords() {
        assertEquals("[1, 3, 9] 3 9 true\n{name: \"Ada\", age: 37} Ada\n", run("""
                let xs be [3, 9]
                add 1 to xs
                set xs to sorted(xs)
                say xs, length(xs), item 3 of xs, xs contains 3
                let p be {"name": "Ada", "age": 36}
                set item "age" of p to p.age plus 1
                say p, item "name" of p
                """));
    }

    @Test
    void functionsRecursionAndClosures() {
        assertEquals("55 9 120\n", run("""
                define fib(n)
                  if n is less than 2 then return n
                  return fib(n minus 1) plus fib(n minus 2)
                end
                define square with x
                  give back x times x
                end
                define fact with n
                  if n is at most 1 then return 1
                  return n times call fact with n minus 1
                end
                say fib(10), square of 3, fact(5)
                """));
    }

    @Test
    void attemptAndFail() {
        assertEquals("caught: boom\nafter\n", run("""
                attempt
                  fail "boom"
                  say "not reached"
                on failure as e
                  say "caught:", e
                end
                say "after"
                """));
    }

    @Test
    void askReadsInput() {
        assertEquals("Name? Hello, Ada\n", run("""
                ask "Name?" into name
                say "Hello, {name}"
                """, "Ada\n"));
    }

    @Test
    void builtins() {
        assertEquals("6 3 1 2 HI 3 [3, 2, 1] [1, 2, 3] 2 text\n", run("""
                let xs be [1, 2, 3]
                say sum(xs), max(xs), min(xs), average(xs), uppercase("hi"), length("abc"), reversed(xs), range(1, 3), sqrt(4), type("x")
                """));
    }
}
