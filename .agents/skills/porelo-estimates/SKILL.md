---
name: porelo-estimates
description: Porelo rules for estimates, timing and the VELOCITY record. Use before analysis or implementation and in every push hand-over.
---

> **BEGIN Shared Skill porelo-estimates** · sha256 `c494aff16e406e8c` · changed 2026-12-13T06:34Z

# porelo-estimates

A bug gets no estimate before it is proven fixed on its real case as `porelo-bugfixing` says.

## Estimates and handovers

- **Before analysis or implementation, report `estimate=<min> alike=<jobs> velocity median=<min>`,
  and the estimate is the wall time from start to Push ready, read from the most alike finished jobs
  in the measured VELOCITY records, each named with its wall minutes; a job recorded only in a stack
  is named with the stack's identifiers and wall minutes, never with a share guessed from it.** The
  median of the issue's size stands beside it for comparison only; a sum of minutes per step is no
  estimate, since lanes, one suite run and one reading serve a whole issue. Label a guess when nothing
  alike is measured, and report the cause at once when elapsed time reaches one and a half times the
  estimate.
- **Timing starts with the first plan reading or brief and ends when the work is ready for handover,
  including waits.** Keep the original estimate and starting size, record measured VM and sub-agent
  times, count returns after first readiness as rework, and explain long waits or size growth. Count
  shared time and token usage only once.
- **Every push handover includes one timing record**:
  `VELOCITY <repo> <issue> size=<XS|S|M|L> start=<UTC> ready=<UTC> est=<min> wall=<min> vm=<min> subagents=<model-effort:sec,...> rework=<n>`.
  Issues built together in one repository share one record, joining identifiers and starting sizes
  with `+`: one estimate for the stack's wall time, the earliest start and the stack's readiness, VM
  time and tokens counted once.

> **END Shared Skill porelo-estimates** · sha256 `c494aff16e406e8c`
