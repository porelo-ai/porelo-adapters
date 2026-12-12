---
name: porelo-bugfixing
description: Porelo rules for fixing a bug fast - reproduce it on the real case on the JVM, find the cause from evidence, the smallest fix with one red test, prove it on the same case, and only then build on as usual. Use when a bug is reported or a bug issue is started.
---

> **BEGIN Shared Skill porelo-bugfixing** · sha256 `e35b517786dc88c1` · changed 2026-12-12T06:02Z

# porelo-bugfixing

A bug is proven fixed before anything else is built for it. Until step 4 holds, the rules of `porelo-estimates`,
`porelo-review` and `porelo-code` on plans, estimates, readings, native builds and full runs wait; from step 5 on
they apply as usual, once.

## Proof first

1. **Reproduce the bug on the real case, on the JVM, within minutes.** The affected part runs here on the JVM
   against the real data the bug was seen on (the real board, the person's own setup), with the credential the
   person's Porelo vault holds, passed on standard input. The result is a measured figure or an observed
   output, never a rig, a model or a guess.
2. **Take the cause from evidence, not from a new analysis.** Read the logs and the journal of the run that
   showed the bug first; then compare the last version that worked with the current one, by the calls it really
   makes, with file and line.
3. **Build the smallest fix, with one small test that fails before it.** JVM only, targeted tests only; no
   contract change, no hand-over, no plan reading and no estimate round before step 4.
4. **Prove the fix with the same run as step 1.** The run that showed the bug shows it gone, on the same real
   case. A fix that does not is a cause not yet understood: back to step 2, never on to step 5.
5. **Only then build on as usual, once:** a contract change and its hand-overs, the native build, the full run
   on a build box or VM, the document checks and the Push ready.

## Pace and tools

- **Within 15 minutes of the start, a measurement or a cause shown by evidence stands in the channel**; without
  one, the agent says what it lacks instead of analyzing on.
- **The run of step 1 is kept as a small program in its repository**, taking its credential on standard input,
  so the next bug in the same part starts from it.
- **A bug seen on a real case counts as fixed only when it is measured gone there**; a rig or a test board alone
  never closes it.

> **END Shared Skill porelo-bugfixing** · sha256 `e35b517786dc88c1`
