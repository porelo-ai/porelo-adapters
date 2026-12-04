# How the adapters answer

What the GitHub and Forgejo adapters answer, what they need from a token, and how each reads its forge. The
[overview](index.md) says how to install them; the [contract documentation](contract.md) gives the recordings and
tests.

## GitHub Actions

### What it answers

- **The head of a branch**: the commit the task last pushed, as GitHub has it.
- **A commit's build**: queued, running, success, failure, cancelled or unknown, across every workflow run of that
  commit, with the failing job's name and the last 64 KiB of its log.
- **Each run of that commit**: the workflow's name and its conclusion, or its state while it has none, the first fifty
  in GitHub's order, also while the build is queued or running.
- **Why it cannot answer**, as distinct cases: a rate limit, a credential GitHub refused, a repository it cannot see.

### The token it reads GitHub with

A fine-grained token, with access to the repositories the tasks push to. Porelo's vault holds it under the name the
project file's `builds.credential` gives.

| Repository permission | Needed for |
|---|---|
| **Actions: Read** | each commit's runs, their jobs and the logs of the jobs |
| **Contents: Read** | where a branch points, and a pull request's merge base |
| **Pull requests: Read and write** | a review: the conversation, the comments and resolving a thread |

- **Without Contents: Read**, a token given Actions alone is refused with 403.
- **Why the head comes from the branch**: it is asked of the branch rather than taken from the newest run, because a
  push GitHub starts no run for would never be seen otherwise, and its "no build" never said.
- **A refused token** is reported with GitHub's own message and what was asked, such as
  `GitHub refused this credential /repos/<owner>/<name>/git/ref/heads/<branch> (403): Resource not accessible by
  personal access token. A build reader needs Actions: Read and Contents: Read on <owner>/<name>`.

### A pull request's review on GitHub

Beside the build, the GitHub adapter serves one person's review of a pull request in Porelo's review profile 2. The
token is lent for each call and kept by neither side.

- **A pull request's facts**: its repository, head, base, merge base, state, and whether GitHub counts it approved at
  its head: every reviewer's last verdict on that commit is an approval. Once merged, also its merge commit and the
  branch it went onto; once merged or closed, when.
- **The open pull request of a branch**, if there is one; it never opens one.
- **Its conversation, page by page**: each line comment and each reply as one result, written by its GitHub account,
  at most 100 results and 1 MiB a page. A thread is named by its first comment's REST ID.
- **One released comment or reply**, written with exactly one call and never repeated: when GitHub's answer is
  lost, the answer is `WriteOutcomeUnknown`, and Porelo decides.
- **One thread resolved**, when Porelo asks: the thread named by its first comment's REST ID reads resolved on
  GitHub afterwards, under the account the token stands for, whoever opened it. A thread already resolved is done
  without a write, a thread the pull request does not hold is `NoSuchThread`, and a lost answer is
  `WriteOutcomeUnknown`.

What it never does and what it leaves out:

- **Resolving is the only state of a thread it changes**: it never approves, requests changes, reopens a thread or
  merges.
- **Left out, with the page saying `partial`**: what profile 2 cannot carry, namely a comment on a file or an
  outdated line, a span over 100 lines, a text over 8192 bytes or with a character the profile refuses.
- **Refused with `NotInProfile` before any call**: a submission asking for what GitHub cannot write, such as a
  general comment, and one that names threads to resolve or carries a judgment. A thread is resolved only when
  Porelo asks for that thread, and a judgment never reaches GitHub.

## Forgejo Actions

### Its API and token

- **The API is named in the project**: Forgejo has no public default API address.
- **A Forgejo on this machine**, such as porelo-host's
  [local forge](https://github.com/porelo-ai/porelo-host/blob/main/doc/local-forge.md), may also be named as
  `api: http://127.0.0.1:<port>/api/v1` on the host's loopback interface; Porelo's
  [ways of working](https://github.com/porelo-ai/porelo/blob/main/doc/way-of-working.md) say when to use one.
- **The token** is held in Porelo's vault and passed to the adapter in each call, as `Authorization: token <token>`
  on API requests.
- **Redirects are refused**; credentials never travel to a redirect destination.
- **Public repositories** can allow anonymous reads, although a configured credential still goes with the adapter's
  requests.
- **Certificates**: like Porelo, the adapter trusts `porelo/ca-certificates.pem` in the account's configuration
  directory beside the public certificate roots. An absolute `XDG_CONFIG_HOME` selects that directory instead of
  the default in the home directory.

### How it reads a build

The adapter reads each workflow's single status.

| Forgejo status | Read as |
|---|---|
| `waiting`, `blocked` | queued |
| `running` | running |
| `success`, `skipped` | successful |
| any other | an unknown verdict naming the value |

- **Across workflows**, failure takes precedence over outstanding runs, then cancellation, then success.
- **Jobs** are named `<workflow_id> / <job name>`, in Forgejo's order.
- **Runs**: every answer but an unknown one names each run by its `workflow_id` with its status, in Forgejo's order.
- **A job that never executed** has no log; this does not make the repository absent.
- **Log tails, job counts and the total log budget** follow the build API's limits.

### Opening the task's pull request

The Forgejo adapter opens the pull request from a task's branch, with the build token the project's
`builds.credential` names.

- **Into the default branch**: it reads the repository's default branch and answers the pull request already open
  from that branch of the same repository, never one from a fork, without opening a second one.
- **Its title** is the one Porelo gives, or else the first line of the branch's newest commit.
- **A cut-off opening**: when the call's time runs out after the request was sent, the next call finds the pull
  request open and answers it.
- **The token then needs `write:repository`** beside `read:repository`; a token that may only read is refused by
  Forgejo, and the answer is a refused credential.

### A pull request's review on Forgejo

Beside the build, the Forgejo adapter serves the same review contract, with what Forgejo's API holds:

- **A pull request's facts**, as on GitHub. It counts as approved at its head when every reviewer's last submitted
  verdict is an approval of that commit, neither dismissed nor stale; a review list longer than one call reads
  counts as not approved.
- **The open pull request of a branch** of the same repository, never one from a fork; opening one is the
  build service's, as [above](#opening-the-tasks-pull-request).
- **Its conversation, page by page**: each line comment of a submitted review as one result, a comment on the same
  file, side and line as the thread's first one counted as its reply. A thread is named by its first comment's ID
  and reads resolved when Forgejo shows who resolved it. A pending review is the reading account's own and is left
  out; a comment that names both sides, or neither, is left out and the page says `partial`.
- **One released single-line comment**, written as one review with exactly one call and never repeated: when
  Forgejo's answer is lost or cannot be read, the answer is `WriteOutcomeUnknown`, and Porelo decides.

What Forgejo's API cannot do:

- **It cannot** answer a comment in its thread, comment on several lines at once, propose a change or resolve a
  conversation.
- **So these are refused with `NotInProfile` before any call**: a reply, a region over more than one line, a
  `suggestion`.
- **`Resolve`** answers `ResolveUnsupported` without a request.

#### Addresses for a review

- **Https only**: the review contract names a repository by https, so the API must be
  `https://<host>[:<port>][/<prefix>]/api/v1` and the pull request's address must lie on the same host and prefix;
  anything else is refused before a request. A Forgejo on plain http serves builds but no review.
- **An empty API**, which the contract reads as the forge's own, is the API at the origin of the address the call
  names: `https://<host>[:<port>]/api/v1` for the pull request's address, or the upstream's for the open pull
  request of a branch. An instance under a path prefix needs its API named.
- **Where the token goes**: then to that address's host, so Porelo names only addresses on its own forge's host.

#### Token scopes for a review

| Scope | Needed for |
|---|---|
| **read:repository** | reading the pull request and its reviews |
| **read:user** | reading, since the facts name the account the token stands for |
| **write:repository** | writing a comment |

A token missing a scope is answered `CredentialRefused`, any other refusal `Failed` with Forgejo's own words.
