# How the adapters answer

What the GitHub and Forgejo adapters answer, what they need from a token, and how each reads its forge. The
[overview](index.md) says how to install them; the [contract documentation](contract.md) gives the recordings and
tests.

What each adapter serves is what its describe names:

| Adapter | Review functions | Build functions |
|---|---|---|
| GitHub | `read`, `open`, `comment` (a reply), `thread-open`, `thread-resolve`, `account`, `sign-in` | `read-status`, `read-log` |
| Forgejo | `read`, `open`, `thread-open`, `account`, `sign-in` | `read-status`, `read-log` |

A function an adapter leaves out, such as `approve` and `merge` on both, is answered `NotSupported` before its forge
is asked anything.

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
| **Pull requests: Read and write** | a review: the conversation, the comments and resolving a thread; opening the task's pull request |

- **Without Contents: Read**, a token given Actions alone is refused with 403.
- **Why the head comes from the branch**: it is asked of the branch rather than taken from the newest run, because a
  push GitHub starts no run for would never be seen otherwise, and its "no build" never said.
- **A refused token** is reported with GitHub's own message and what was asked, such as
  `GitHub refused this credential /repos/<owner>/<name>/git/ref/heads/<branch> (403): Resource not accessible by
  personal access token. A build reader needs Actions: Read and Contents: Read on <owner>/<name>`.

### Signing in at GitHub

- **The grant**: `sign-in` answers GitHub's device grant at the instance's web host, `https://<host>/login/device/code`
  and `https://<host>/login/oauth/access_token`, on github.com and on an Enterprise Server alike. The person types a
  code shown by Porelo into any browser; Porelo runs the grant and renews the token, the adapter only describes it.
- **The address** `sign-in` takes is the instance's web address, such as `https://github.com/`; the API's address,
  `https://api.github.com` or `https://<host>/api/v3`, is refused before anything is answered.
- **The client** is a GitHub App with the device flow enabled and no client secret. The adapter answers the client
  id Porelo gives from the person's settings for the instance, so an organization may sign in with an App of its
  own. With none given, it answers Porelo's own App at github.com, whose public client id it ships, and none at an
  Enterprise Server, whose App its administrator registers.
- **What the token reaches**: no scopes are asked, since an App's user token reaches what both the App's
  permissions and the person's own access allow, on the repositories where the App is installed. The App needs the
  permissions of the table above, plus **Contents: Read and write** for Porelo's push.
- **How long it holds**: Porelo's App at github.com issues user tokens that do not expire; they hold until they
  are revoked. An Enterprise Server's App with expiring user tokens on issues one for eight hours with a refresh
  token, which Porelo uses at the token URL.
- **`account`** answers whose a token is, by `GET /user`: the account's numeric id and login. A token GitHub does not
  know is answered `CredentialRefused`.

### Opening the task's pull request on GitHub

The GitHub adapter opens the pull request from a task's branch through its review service (function `open`), with
the review token Porelo lends for the call, at the instance the call names.

- **The upstream** may be the repository's web address, or its ssh address, `[user@]<host>:<owner>/<name>[.git]` or
  `ssh://[user@]<host>[:<port>]/<owner>/<name>[.git]`, whose host must be the instance's web host, `github.com` or
  an Enterprise Server's host; any other is refused before a request, and the token goes only to the API.
- **The branch** is one git would name: segments of letters, digits, `.`, `_` and `-`, none empty or starting with a
  dot.
- **Into the default branch**, under whatever name GitHub gives it: it answers the pull request already open from
  that branch of the same repository without opening a second one. A create GitHub refuses because one already
  exists reads the open one again and answers it, opened false.
- **Its title** is the one Porelo gives, or else the first line of the message of the branch's newest commit, or the
  branch's name when that has no words.
- **An opening that may have landed**: when the call's time runs out after the request was sent, or GitHub answers
  it with anything but a refused credential, a missing repository or a rate limit, the answer is `Unreachable`; the
  next call finds the pull request open and answers it.
- **A refused token**: a 401, or a 403 saying the token lacks a permission, is `CredentialRefused`.
- **Its address** is the pull request's on the instance's web host,
  `https://<web host>/<owner>/<name>/pull/<number>`, as the open pull request of a branch is named.
- **The branch's newest commit** is read with one request of the adapter's own, since the forge client has no call
  for a branch; it goes to the API only and follows no redirect.

### A pull request's review on GitHub

Beside the build, the GitHub adapter serves one person's review of a pull request in Porelo's review profile 2. The
token is lent for each call and kept by neither side. Each call names the instance by its web address,
`https://github.com/` or an Enterprise Server's `https://<host>[:<port>]/`, and the adapter asks its API,
`https://api.github.com` or `https://<host>[:<port>]/api/v3`; an empty address, the API's own address or anything
else is refused before a request.

- **A pull request's facts**: its repository, head, base, merge base, state, and whether GitHub counts it approved at
  its head: every reviewer's last verdict on that commit is an approval. Once merged, also its merge commit and the
  branch it went onto; once merged or closed, when.
- **The open pull request of a branch**, if there is one, of the same repository, never one from a fork.
- **The task's pull request opened** (function `open`), under the account the token stands for, into the
  repository's default branch, or else the one already open from that branch is answered without a second one.
  It needs **Pull requests: Read and write**; a token that may only read is refused by GitHub, and the answer is
  `CredentialRefused`. [Opening the task's pull request on GitHub](#opening-the-tasks-pull-request-on-github) says
  how.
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
  merges; `approve` and `merge` are answered `NotSupported`.
- **Left out, with the page saying `partial`**: what profile 2 cannot carry, namely a comment on a file or an
  outdated line, a span over 100 lines, a text over 8192 bytes or with a character the profile refuses.
- **Refused with `NotInProfile` before any call**: a submission asking for what GitHub cannot write, such as a
  general comment, and one that names threads to resolve or carries a judgment. A thread is resolved only when
  Porelo asks for that thread, and a judgment never reaches GitHub.
- **`Post` says what it writes**: `opens` true writes a new thread (`thread-open`), false a reply (`comment`). A
  document that says otherwise, a reply sent as a new thread or the reverse, is refused with `NotInProfile` naming
  `porelo/replyTo`, before any call.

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

The Forgejo adapter opens the pull request from a task's branch through its review service (function `open`), with
the review token Porelo lends for the call, at the instance the call names.

- **The upstream** may be the repository's web address on the API's origin, or its ssh address,
  `[user@]<host>:<owner>/<name>[.git]` or `ssh://[user@]<host>[:<port>]/<owner>/<name>[.git]`, whose host must be
  the API's; any other is refused before a request, and the token goes only to the API.
- **The branch** is one git would name: segments of letters, digits, `.`, `_` and `-`, none empty or starting with a
  dot.
- **Into the default branch**, under whatever name Forgejo gives it: it answers the pull request already open from
  that branch of the same repository into it, never one from a fork or into another branch, without opening a
  second one. A list of open pull requests without its count is read for at most ten pages.
- **Its title** is the one Porelo gives, or else the first line of the branch's newest commit.
- **An opening that may have landed**: when the call's time runs out after the request was sent, or Forgejo
  answers it with anything but a refused credential, a missing repository or a rate limit, the answer is
  `Unreachable`; the next call finds the pull request open and answers it.
- **The review token needs `write:repository`** beside `read:repository`; a token that may only read is refused by
  Forgejo, and the answer is `CredentialRefused`.
- **Its address** is the pull request's on the API's own origin, `<web root>/<owner>/<name>/pulls/<number>`, as the
  open pull request of a branch is named.
- **On this machine**: an instance `http://127.0.0.1:<port>/` on the loopback interface opens it too, as
  [Addresses for a review](#addresses-for-a-review) says.

### A pull request's review on Forgejo

Beside the build, the Forgejo adapter serves the same review contract, with what Forgejo's API holds:

- **A pull request's facts**, as on GitHub. It counts as approved at its head when every reviewer's last submitted
  verdict is an approval of that commit, neither dismissed nor stale; a review list longer than one call reads
  counts as not approved.
- **The open pull request of a branch** of the same repository, never one from a fork; opening one is described
  [above](#opening-the-tasks-pull-request).
- **Its conversation, page by page**: each line comment of a submitted review as one result, a comment on the same
  file, side and line as the thread's first one counted as its reply. A thread is named by its first comment's ID
  and reads resolved when Forgejo shows who resolved it. A pending review is the reading account's own and is left
  out; a comment that names both sides, or neither, is left out and the page says `partial`.
- **One released single-line comment**, written as one review with exactly one call and never repeated: when
  Forgejo's answer is lost or cannot be read, the answer is `WriteOutcomeUnknown`, and Porelo decides.

What Forgejo's API cannot do:

- **It cannot** answer a comment in its thread, comment on several lines at once, propose a change or resolve a
  conversation.
- **So a reply, a `Post` with `opens` false, is answered `NotSupported` for the function `comment`**, and `Resolve`
  for `thread-resolve`, both without a request.
- **Refused with `NotInProfile` before any call**: a region over more than one line, a `suggestion`, and a reply
  document sent with `opens` true, naming `porelo/replyTo`.

#### Addresses for a review

- **The instance's web root**: each review call names the instance, `https://<host>[:<port>][/<prefix>]/`, or the
  same on `http` at `127.0.0.1`, `[::1]` or `localhost`, where a host's own Forgejo answers, and the adapter asks its
  API at `api/v1/` below it. The pull request's address, and an upstream named by its web address, must lie on the
  same origin and prefix. Anything else, an empty address, the API's own address and http elsewhere included, is
  refused before a request, so the token never crosses a network in the clear.
- **A Forgejo on http at the loopback interface** opens the task's pull request and finds the open one of a
  branch, but its review is not read: the review contract names a pull request's repository by https only.

#### Signing in at Forgejo

- **The grant**: Forgejo offers no device grant, so `sign-in` answers the browser grant: the browser goes to
  `<root>login/oauth/authorize` and comes back to a loopback address on the machine Porelo runs on, with PKCE, and
  the code becomes a token at `<root>login/oauth/access_token`. Porelo runs the grant and renews the token, the
  adapter only describes it.
- **The address** `sign-in` takes is the instance's web root, `https://<host>[:<port>][/<prefix>]/`, or the same over
  http on the loopback interface; the API's address ending in `api/v1/` is refused.
- **The client** is the public OAuth2 application the instance's administrator registered once, without a client
  secret and with a loopback redirect; Forgejo accepts the loopback redirect on any port. The adapter answers the
  client id Porelo gives from the person's settings for the instance, and none when none is given.
- **The scopes** asked are `write:repository read:user`, the review token's scopes below; Forgejo holds a signed-in
  token to them, so it writes no issue and reads no organization.
- **How long it holds**: Forgejo's access token holds for an hour by default and comes with a refresh token, which
  Porelo uses at the token URL without a client secret.
- **`account`** answers whose a token is, by `GET /api/v1/user`: the account's id and login. A token Forgejo refuses,
  such as one of a deleted application, is answered `CredentialRefused`.

#### Token scopes for a review

| Scope | Needed for |
|---|---|
| **read:repository** | reading the pull request and its reviews |
| **read:user** | reading, since the facts name the account the token stands for |
| **write:repository** | writing a comment, opening the task's pull request |

A token missing a scope is answered `CredentialRefused`, any other refusal `Failed` with Forgejo's own words.
