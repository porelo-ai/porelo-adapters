# Simulated model

This published library, `porelo-simulated-model`, is a small test program that answers a real agent program in place of
Anthropic's Messages API, from files beside the test. It is for tests only, uses nothing of Porelo, and needs no Maven
to run: `java -cp <class path> org.fuin.porelo.simulated.model.Main`.

An answer can hold values known only during the run: each has an expression that finds it in the newest message, and one
that finds nothing, or several different texts, counts as a missing answer.

[Simulated model](../doc/simulated-model.md) describes its start, the files of answers and what a test reads.
