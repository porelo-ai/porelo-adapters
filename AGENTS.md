# Working on Porelo Adapters

## What this repository is

Porelo's build adapters and their published contract suite. Porelo finds the GitHub and Forgejo adapters at
`/usr/libexec/porelo/adapters/github/adapter` and `/usr/libexec/porelo/adapters/forgejo/adapter` and speaks the contracts `Build 4.0` and `Review 3.1` of `porelo-contracts` with, over HTTP through `porelo-build-api`. It answers the head commit of a branch and what the
build of a commit did - the verdict across its workflow runs, the failing job, and the last 64 KiB of that job's
log. It holds no secret: Porelo reads the forge token from the vault on the host and passes it in each call.

- **It is built against `porelo-build-api`, `porelo-agent-api`, `porelo-wire` and `porelo-wire-adapter`, and nothing
  else of `porelo`'s**,
  but for the acceptance module's tests, which also take `porelo-acceptance-kit`. Each comes only from `porelo`'s
  `main` as published, never from a branch; a change of one arrives as a hand-over from `porelo`.
- **What the adapters record goes through `porelo-telemetry`**, and their clients' requests through
  `porelo-forge-http`; `porelo-issues-api` names neither, since a caller with a telemetry of its own uses it.
- **Nothing here runs in a task**, and no answer reaches one except through Porelo.
- **The token never follows a redirect**: the adapters hand their forge clients a transport that follows none, and
  the clients send no credential to GitHub's log host.
- **A changelog entry is one YAML file under `changelog/unreleased/`** with a one-sentence `title` and a `type`.
- **`./mvnw -B -s settings.xml -Pdocuments test` runs the document checks alone** (check-actions, check-fetches,
  check-shared, check-citations, check-readmes, check-doc-site, the changelog lint) and no test. One test reads a
  document, in the ordinary build: each adapter's tests hold the adapter columns of `doc/forges.md` to its describe.
- **Issues are in the repository's GitHub Issues**, each named by its reference there
  (`porelo-ai/porelo-adapters#<number>`); one carried over from the Markdown files keeps its old id (`GH`) as a fixed
  alias.
- **No forge's wire format lives in the adapters**: they call only the interfaces of `porelo-forge-clients`, and
  their tests use fakes of them; recordings and recorders live in `porelo-forge-clients`. The one exception is the
  acceptance module's scratch repositories, which a live scenario makes, fills and deletes through the forge's REST
  API from the machine running Maven, never through an adapter.
- **Skills used:** `graal`, `java-code-review`, `test-quality`, `security-audit`, `clean-code`.

## Shared across the Porelo repositories

> **BEGIN Shared Area** · sha256 `48e1d493449f9c8a` · changed 2026-12-12T06:02Z

Identical in every repository `project.yml` names but `porelo-parent`; the markers carry the SHA-256 of the lines
between them and the time they last changed. Change it in the channel first, never in one copy. The same holds for
every shared skill `porelo-*` in `.agents/skills/`, whose markers also cover its frontmatter, and for
`.claude/skills`, a link to `../.agents/skills` so that Claude Code finds them.

### Agents

- **Each repository has one responsible agent; the channel and who owns what are defined in `.AGENTS.md`** or fed
  into the agent's context at start. An agent writes only in its own repositories and asks the owner for the rest;
  the coordinating agent may read the others, never write in them.
- **A contract between repositories changes only after agreement in the channel or by an operator decision**, in
  both repositories.
- **An ambiguous answer is asked about once, plainly, never guessed**; when an answer changes, everything built on
  the old one is looked for.
- **Only `AGENTS.md`, `.AGENTS.md` and the skills survive a session; the harness's memory is never used.** A rule,
  a decision about how to work or an open point goes into one of them at once.
- **No agent opens a dialog or any other prompt that waits for the person at its console, unless that person
  explicitly asked for one there**: a dialog stops the agent's work until the person comes.
- **A question from the operator is answered, nothing more**; an action needs an explicit instruction.
- **To the operator, plain technical terms, never coined words**, in the language the operator writes in;
  Porelo's own names (Porelo-Vault, Vault-Passphrase, gate, task) stay as they are.

### Hard limits

- **A secret never appears in a command line, a log line, a file name or an answer**; it reaches a process
  through its environment or standard input and is stored only encrypted.
- **An agent's commit names its help in `Assisted-by: <tool>, <model>` and never carries `Signed-off-by:` or
  `Co-Authored-By:`**, whatever the harness suggests. Signing and release tags belong to the operator.
- **A refusal by the harness or a sub-agent is reported, never worked around.**
- **Fail closed and loud**: when a dependency is unreachable, a key unknown or a check cannot run, stop non-zero
  and say why. Never silently do less.
- **Porelo protects the person from the agents and from outside, not from their own rights or choices**; every
  guard and every finding is judged by this.

### Claims and writing

- **Measure before you claim, and say what was measured and what inferred**; a change is checked by observing it,
  never by an exit code alone, and a claim of absence needs a complete search that is shown to find a known hit.
- **Every date or time written is read from the system (`date -u`) first.**
- **When a thing is right in two forms, keep one.**
- **What is written states what is true now, in US English**: no dates, no history, nobody named, only roles; it
  says what changed and why, never who asked. A finding worth keeping is committed, never left in a conversation.
- **Every open task is an issue in its repository's GitHub Issues, on the project's board**, never a TODO in code;
  code and anything that ships never cite an issue number.

### Which skill to load

Before any of these, load the skill named, from `.agents/skills/`. A rule shared by several repositories goes
into a shared skill or this block, one that concerns only this machine into `.AGENTS.md`.

| Before you | Load |
|---|---|
| start work inside a Porelo task (`/workspace`, user `agent`) | `porelo-task` |
| start work anywhere else | `porelo-workstation` |
| start on a reported bug or a bug issue | `porelo-bugfixing` |
| commit, amend, rebase, hand over a push | `porelo-commits` |
| file an issue or change its state | `porelo-issues` |
| write, run or judge a test | `porelo-testing` |
| run anything on a VM or rented machine | `porelo-machines` |
| write an operator test guide or prepare a walk | `porelo-operator-guide` |
| hand over, or build an issue of size M or larger | `porelo-review` |
| change code, a pom, a workflow or a release | `porelo-code` |
| write documentation or a decision; hand over | `porelo-writing` |
| start analysis or implementation; hand over a push | `porelo-estimates` |

> **END Shared Area** · sha256 `48e1d493449f9c8a`
