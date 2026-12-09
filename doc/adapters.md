# How the adapters answer

What the GitHub and Forgejo adapters answer, what they need from a token, and how each reads its forge. The
[overview](index.md) says how to install them; the [contract documentation](contract.md) gives the cases
every adapter is held to.

What each adapter serves is what its describe names:

| Adapter | Review functions | Build functions |
|---|---|---|
| GitHub | `read`, `open`, `comment` (a reply), `thread-open`, `thread-resolve`, `account`, `sign-in`, `list`, `close`, `fork` | `read-status`, `read-log` |
| Forgejo | `read`, `open`, `thread-open`, `account`, `sign-in`, `list`, `close`, `fork` | `read-status`, `read-log` |

| Adapter | Directory functions | Administration functions |
|---|---|---|
| GitHub | `profile`, `keys`, `membership`, `reach`, `installation`, `revision` | `deploy-keys`, `repository-create` |
| Forgejo | `profile`, `keys`, `membership`, `reach`, `repositories`, `revision` | `deploy-keys`, `repository-create` |

| Adapter | Issues functions |
|---|---|
| GitHub | `read`, `create`, `edit`, `comment`, `board`, `labels`, `label-edit`, `account`, `sign-in` |
| Forgejo | none: it serves no issues service |

Every service of both adapters takes a credential of kind `token`. A function an adapter leaves out, such as
`approve` and `merge` on both, `repositories` on GitHub and `installation` on Forgejo, is answered `NotSupported`
before its forge is asked anything. Forgejo also answers `NotSupported` for the function `keys:signing`, since it
lists no signing keys; the describe names `keys`, and the answer is decided per call.

A forge's successful answer of more than 32 MiB is refused before any of it is parsed, so a forge cannot make an
adapter hold an answer of any size. A job log is read by a call of its own, which the client reads to its end keeping
its last 1 MiB, of which the adapter keeps 64 KiB.

### What each adapter tells Porelo about its forge

Each adapter declares five facts in its describe, so that Porelo shows and uses them without knowing the forge:
where the forge keeps CI definitions, which web host an API host answers for, where a person revokes an authorized
token, the path of its SSH key settings page, and further hosts with the label Porelo shows for them.

| Fact | GitHub | Forgejo |
|---|---|---|
| CI paths | `.github/workflows/`, `.github/actions/` | `.forgejo/workflows/`, `.gitea/workflows/`, `.github/workflows/`, `.github/actions/` (Forgejo Actions also runs GitHub's) |
| API aliases | `github.com` answered by `api.github.com` | none: the API is under the instance's own host |
| Revocation hints | a phrase for client ids starting `Iv` (Authorized GitHub Apps), one for `Ov` (Authorized OAuth Apps), and one naming both for any other | one phrase for any client id: Applications, Authorized OAuth2 Applications |
| Key settings page | `settings/keys` | `user/settings/keys` |
| Known hosts | `githubusercontent.com` labeled `GitHub` | `codeberg.org` labeled `Codeberg` |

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
- **A refused token** is reported with the repository and what the token needs, such as
  `GitHub does not take this credential for <owner>/<name>: it is expired, revoked or wrong, or lacks Actions: Read
  and Contents: Read`.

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
- **How long it holds**: as the App's user-to-server token expiration says. With it on, a token holds eight hours
  and comes with a refresh token, which Porelo uses at the token URL; with it off, a token holds until it is
  revoked.
- **`account`** answers whose a token is, as the GitHub client reads the signed-in user: the account's numeric id
  and login. A token GitHub does not know is answered `CredentialRefused`.

### Opening the task's pull request on GitHub

The GitHub adapter opens the pull request from a task's branch through its review service (function `open`), with
the review token Porelo lends for the call, at the instance the call names.

- **The upstream** may be the repository's web address, or its ssh address, `[user@]<host>:<owner>/<name>[.git]` or
  `ssh://[user@]<host>[:<port>]/<owner>/<name>[.git]`, whose host must be the instance's web host (`github.com`, or
  an Enterprise Server's host). `ssh.github.com` is taken by the directory and administration services only, and any
  other host is refused before a request. The token goes only to the API.
- **The branch** is one git would name: segments of letters, digits, `.`, `_` and `-`, none empty or starting with a
  dot.
- **Into the default branch**, under whatever name GitHub gives it: it answers the pull request already open from
  that branch of the same repository without opening a second one. A create GitHub refuses because one already
  exists reads the open one again and answers it, opened false.
- **Its title** is the one Porelo gives, unless that is empty or only whitespace, or else the first line of the message
  of the branch's newest commit, or the branch's name when that has no words.
- **An opening that may have landed**: when the call's time runs out after the request was sent, or GitHub answers
  it with anything but a refused credential, a missing repository or a rate limit, the answer is `Unreachable`; the
  next call finds the pull request open and answers it.
- **A refused token**: a 401, or a 403 saying the token lacks a permission, is `CredentialRefused`.
- **Its address** is the pull request's on the instance's web host,
  `https://<web host>/<owner>/<name>/pull/<number>`, as the open pull request of a branch is named.
- **The branch's newest commit** is read through the GitHub client's comparison of the branch with itself, at the
  API only, following no redirect.

### A pull request's review on GitHub

Beside the build, the GitHub adapter serves one person's review of a pull request in Porelo's review profile 2. The
token is lent for each call and kept by neither side. Each call names the instance by its web address,
`https://github.com/` or an Enterprise Server's `https://<host>[:<port>]/`, and the adapter asks its API,
`https://api.github.com` or `https://<host>[:<port>]/api/v3`; an empty address, the API's own address or anything
else is refused before a request.

- **A pull request's facts**: its repository, head, base, merge base, state, and whether GitHub counts it approved at
  its head: every reviewer's last verdict on that commit is an approval. Once merged, also its merge commit and the
  branch it went onto; once merged or closed, when.
- **Where a pull request comes from**, beside its facts and in each row of a list: the login and numeric id of the
  account that opened it, the head branch, the owner of the repository the head branch lies in, the base branch and
  when it was opened, in UTC to the second. A part GitHub does not say is left out. In a list, a row whose head
  repository is gone leaves the owner out; a single pull request whose head repository is gone is answered `Failed`,
  since its facts need that repository. A `body` and a close's `comment` are held to the text
  rules of a posted document, at most 65,536 characters (Unicode scalar values) each, as Review2 states for them
  and for each message of Post's document; the adapter does not check the 1 MiB Review2 names for a
  whole document.
- **The open pull request of a branch**, if there is one, of the repository itself, or of the fork whose owner
  `from` names, matched by owner and branch together, never by the branch alone. Without a title, the subject of the
  branch's newest commit is read in the account's fork of the upstream, under whatever name it bears now: found among
  the upstream's direct forks, at most five pages of 100, as the fork whose owner is the account. With no such fork,
  or one beyond those pages, the open is refused `Unreachable`; a repository of the upstream's name that is no fork
  of it, or a fork of another fork, is never read.
- **The task's pull request opened** (function `open`), under the account the token stands for, into the
  repository's default branch, or else the one already open from that branch is answered without a second one. With
  `from` the branch is the fork owner's: the create names `<owner>:<branch>`. A `body` becomes the description; it
  passes the text rules of a posted document, and a mention in it is written as a code span, so it notifies no one.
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
- **A conversation read GraphQL alone refuses**: GitHub answers a query it refuses with a 200 and errors of its own,
  which a token REST accepts can meet. The first error of a type the contract has a word for names the answer:
  `FORBIDDEN` is `CredentialRefused`, `NOT_FOUND` is `NoSuchPullRequest`; any other is `Failed`.

- **A repository's pull requests** (function `list`), one state at a time, newest created first, optionally of one author
  (compared as GitHub compares logins), 30 to a page. The cursor is the number of GitHub's next page, and a page the
  state or author empties is read on, up to five of GitHub's pages in one call. Each row names the pull request's web
  address, number, title, head commit and state; GitHub lists merged and closed ones together, and the adapter tells
  them apart by the merge time. The order is GitHub's default for the list, which a recording of two pull requests
  opened in turn shows as newest created first; the adapter sends no sort of its own.
- **A pull request closed without merging** (function `close`): one already closed or merged is done without a
  write, and without the comment. A `comment` is posted first as the token's account, under the text rules of a
  posted document, unless that account already posted the same text there, so a call made again after a lost answer
  posts no second one. Each write is sent once; a lost answer, to the comment or to the close, is
  `WriteOutcomeUnknown`.
- **A repository forked** (function `fork`) into the account the token stands for, or the fork already there
  answered with `forked` false. The fork already there is found among the upstream's direct forks, at most five
  pages of 100, as the one the account owns, under whatever name it bears now, before GitHub is asked to fork; an
  upstream with more forks than that is a failure, never forked again blind. With none found, a repository of the
  upstream's name in the account that is no fork of it is a failure too. Forking into an
  organization with an explicit name, GitHub was recorded making a second fork when asked again under another name,
  and refusing when asked under the name the first fork took; what it answers to this adapter's own call, into the
  token's account under the upstream's name, is not recorded. GitHub documents that a fork's contents may not be there
  when it answers, so the call waits, within its length, until the fork's default branch reads; in three recorded
  runs they read at once. A fork whose answer is lost, or that cannot be read, is `WriteOutcomeUnknown`.
- **A repository GitHub does not show** is answered `NoSuchRepository` by the list and the fork, as one the token may not see is.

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

### Accounts, keys and repositories on GitHub

The directory service answers reads about an instance's accounts, keys and repositories and changes nothing. Each
call names the instance by its web address, as a review call does, and an address that is no instance's is refused
before a request.

- **`profile`**: a person's public profile, read without a token; a name or an email address GitHub does not show
  is absent. A login GitHub does not know is `NoSuchAccount`.
- **`keys`**: a person's public Ed25519 keys, as `ssh-ed25519 <base64>` without a comment, repeats left out; the
  keys they sign in with are read from the person's key page on the instance's web host, which asks no API and spends
  no rate limit; the keys GitHub lists for commit signing are read from its API. Read without a token, at most 20
  pages of 100.
- **`membership`**: an active administrator of the organization is `owner`, any other active member `member`. A
  login that is no member is `none` only when the token sees every member, as an administrator's or an installation's
  does. A 404, for an organization GitHub does not know or one the token may not see, is `NoSuchOrganization`; a
  token that is a member but sees no other, or a 403 that says the token lacks the permission to see the members,
  says nothing of the person and is a failure. Without a login the token's own account is asked.
- **`reach`**: how far the token goes for each need of founding a repository, in the order `members`,
  `administration`, `contents`, `workflows`, from what GitHub answers to a read of the members, the deploy keys and
  the commits. A read GitHub refuses for want of the permission is `missing`; one it grants is `ready` for `members`
  and `unknown` for the three that need a write, which no read shows; a 401 on the read of the token's own account is `CredentialRefused`, and any other failure is `unknown`. The
  permission is named as a fine-grained token's, such as `Administration: Read and write`. When the client
  shows the token's classic scopes, they decide the three that need a write; for any other token none is read.
- **`installation`**: whether an installation token sees at least one repository.
- **`revision`**: the newest commit of a repository's default branch as a full commit id, or none for an empty
  repository.

`repositories` is not served: GitHub's client does not list an organization's repositories.

### Deploy keys and new repositories on GitHub

The administration service writes with the token, each write sent once; a write whose answer is lost is
`WriteOutcomeUnknown`, and Porelo reads before it sends again. No key's text and no token appears in a failure.

- **`deploy-keys`** lists a repository's deploy keys, every page of 100; a list that repeats a key, or that holds
  2,000 keys or more, is a failure. It adds a key unless the repository holds that key already, which is answered
  with its id and `added` false, and it removes a key by id; one already gone is done.
- **`repository-create`** makes an empty repository in an organization, with no initial commit, private as asked, or
  answers the one already there with `created` false. A name taken a moment ago is read again and answered. GitHub
  takes no default branch at creation: the first branch pushed becomes the default.

### Issues and project boards on GitHub

The issues service (`org.fuin.porelo.Issues1`) reads and writes GitHub's issues and the boards of its projects
(Projects, the second version), with the token lent for each call. The adapter knows nothing of the planner's stories
or stages: it answers GitHub's issues as the contract's plain issues, and a field's options in GitHub's own words.

- **A reference** is `<owner>/<repository>#<number>`. **A scope** is a repository's https address, or for a board a
  project's: `https://github.com/orgs/<org>/projects/<number>`. A project owned by a user is answered `NoSuchScope`,
  since GitHub's client reads an organization's projects only.
- **`read`** answers an issue with its labels, assignees, type, sub-issues, the issue it waits for, its parent and
  its own issue fields. Its state is `open`, `completed` or `not planned`, GitHub's closed reasons, and its
  transitions are the states an `edit` may move it to. Its version changes with every change of the issue itself and
  is the same whether a `read` or a board page answered it, so an `edit` at a version from a board page conflicts
  only when the issue changed.
- **`board`** reads a project's items in pages of at most 100 issues and 1 MiB, the project's fields and their
  options on the first page; an item that is a draft or a pull request is left out, and a page GitHub finds too
  costly is asked again smaller. A project's date and iteration fields are listed, but their values are not yet
  answered. With `unlisted`, it reads a repository's open issues that are not on the project,
  with each author and how the author stands to the repository. The adapter keeps one copy of each board per token,
  made by one walk of its items and taken on by each call that needs it as far as the call's time allows: a board read's
  pages are cut from it, and a repository's read takes from it which issues are on the board. A create, edit or board
  write through the adapter keeps the copies of its token: before it, the board's time is read once; after it, exactly
  the issues it touched are read back with their board values, a hundred a request, and laid on the copy, which is
  written to its file again. The next read with a token made before the write is then answered as a delta of exactly
  those issues, without reading the board's items, while the board's time is no later than the latest of them and
  was the copy's own before the write; GitHub's item list, which may still show an issue as it stood before the write,
  never wins over what was read back. An issue that could not be read back is read by name at the board's next look,
  before it answers. A label's write, a failed create and any other token's copies end as before. A read's last page answers its change token; given back, a board unchanged
  since then is answered `unchanged`. The token carries what it marks, so an adapter started anew judges it: for a
  board the time GitHub last changed the project with its fields, for a repository its open issues and that time.
  GitHub moves that time for an item added, removed or archived, a value set, and an issue edited, labelled, typed,
  assigned, transferred, closed or deleted, but not for a sub-issue or a blocking issue linked. The adapter closes that
  gap itself: before a board read answers from a copy that was last checked an hour ago or more, one asked with a
  change token included, and before a copy taken from its file answers, it walks the board's item stamps (times and sub-issue and blocking references, a
  hundred items a page, by repository side by side) and reads again by id only the issues that are new, changed or
  linked differently; items gone from the stamps leave the copy. A check that finds a difference makes a new copy, and
  a read with a token is then answered whole; the old copy stays as it was for the reads already paging through it. A link made on GitHub outside Porelo therefore shows
  in a whole read within an hour. A check that fails other than by the rate limit drops the copy, and the board is
  walked anew.
  A finished copy is also kept in a file per board and token under `$XDG_CACHE_HOME/porelo/adapters/github/boards/`
  (owner-only, named by a digest that holds no token), so an adapter started anew answers a board unchanged since
  from it without a walk; a file that is of another version, does not parse, is too large or was made for other
  fields is deleted and read as absent; a write through the adapter deletes them all and writes again those of the
  copies it lays its issues on.
  A board changed since a token of this credential, scope and fields is answered as a delta when the adapter still holds
  the copy the token's read was made from: the items GitHub's filter shows changed since the token's day are read again,
  the items that left are found by comparing GitHub's count of items, and the read answers only those issues and the
  references gone; where that cannot be shown to account for the board's change, it answers the whole board.
  `Unlisted` reads the open issues not on a board of several repositories in one call, four repositories at a time:
  each list comes out on the last page unchanged, whole or refused alone, and the issues of all lists are paged in the
  order asked from a result held in memory for a few minutes; after a rate limit the rest run one by one, and a limit
  whose wait is longer than 10 seconds fails the whole call.
  `BoardIssues` reads up to 100 named issues with their board values in batched GraphQL calls by number, answering
  null for an issue or number GitHub shows none of, and stops before the answer would pass 1 MiB.
- **`create`** creates an issue, places it on the project `board` names and sets its fields there, links its parent
  and the issues it waits for. Every field and option is checked before the first write; a step that fails after the
  issue exists is answered `Refused` naming the step and the issue made.
- **`edit`** replaces each member given whole at the version read: a stale version is answered `Conflict` and a
  member, field or option GitHub cannot hold `Refused`, both before anything is written. Its fields are the
  organization's issue fields; a project's fields are written by `board` writes.
- **`comment`** posts a comment, and reads an issue's comments in pages; **`labels`** lists a repository's labels and
  adds one it lacks; **`label-edit`** deletes a label or updates its name, color and description, each found by its
  name in any case as GitHub finds it. A label the repository lacks is answered as not deleted or as no label, a
  repository GitHub does not find `NoSuchScope`, and a new name another label holds `Refused` naming `name`.
- **`board` writes** take up to 100 changes, each sent once and answered by its own outcome: `add` places an issue
  on the project, `keep` sets fields of one on it, `remove` takes it off (one already off is done). A field the
  project lacks is set on the organization's issue field of that name, such as GitHub's Priority; a name neither
  holds is refused.
- **How an edit reaches GitHub:** the members that change (title, body, type, labels, assignees and the issue's own
  fields) go in one REST update of the issue. That update replaces every issue field value the issue holds, so the
  values not changed are sent back as they stand, and a value of a kind the update cannot carry, such as a
  multi-select's, is refused naming its field before anything is written. A project's field values go in GraphQL
  mutations of at most 10 values; a parent, a sub-issue and an issue waited for are each linked by one REST call.

Every write is sent once; a write whose answer is lost is `WriteOutcomeUnknown`, and the caller reads before it sends
again. The adapter process keeps GitHub's rate limit between calls: while the limit is spent it answers `RateLimited`
with GitHub's wait before asking anything, and it spaces the issues and comments it creates as GitHub asks of content
writes. No token appears in a log line or a failure.

## Forgejo Actions

### Its API and token

- **The API is named in the project**: Forgejo has no public default API address.
- **A Forgejo on this machine**, such as porelo-host's
  [local forge](https://github.com/porelo-ai/porelo-host/blob/main/doc/local-forge.md), may also be named as
  `api: http://127.0.0.1:<port>/api/v1` on the host's loopback interface; Porelo's
  [ways of working](https://github.com/porelo-ai/porelo/blob/main/doc/way-of-working.md) say when to use one. An
  http API is taken only at `127.0.0.1`, `[::1]` or `localhost`, the hosts the review service takes over http; any
  other host needs https, and an http API there, or an address that does not parse, is refused before any request,
  so the token never travels in the clear.
- **The token** is held in Porelo's vault and passed to the adapter in each call, which hands it to the Forgejo
  client for that call's API requests.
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
- **Into the default branch**, under whatever name Forgejo gives it: it answers the pull request already open into it
  from that branch of the repository itself, or of the fork `from` names, never the branch alone and never one into
  another branch, without opening a second one; with `from` the create names `<owner>:<branch>`, and a `body` becomes
  the description under the text rules of a posted document, at most 65,536 characters (Unicode scalar values), as
  Review2 states. A list of open pull requests without its count is read for at most ten pages.
- **Its title** is the one Porelo gives, unless that is empty or only whitespace, or else the first line of the newest
  commit of the branch, read in the account's fork of the upstream, under whatever name it bears now: found among the
  upstream's forks, at most five pages of 50, as the fork whose owner is the account and whose parent is the upstream.
  With no such fork, or one beyond those pages, the open is refused `Unreachable`.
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
- **Where a pull request comes from** and **the open pull request of a branch**, of the repository itself or of the
  fork whose owner `from` names, as on GitHub, the branch being Forgejo's label of the head, which names it even where
  its `ref` is `refs/pull/<n>/head`; opening one, with `from` and a `body`, is described
  [above](#opening-the-tasks-pull-request).
- **Its conversation, page by page**: each line comment of a submitted review as one result, a comment on the same
  file, side and line as the thread's first one counted as its reply. A thread is named by its first comment's ID
  and reads resolved when Forgejo shows who resolved it. A pending review is the reading account's own and is left
  out; a comment that names both sides, or neither, is left out and the page says `partial`.
- **One released single-line comment**, written as one review with exactly one call and never repeated: when
  Forgejo's answer is lost or cannot be read, the answer is `WriteOutcomeUnknown`, and Porelo decides.

- **A repository's pull requests** (function `list`), a pull request closed without merging (function `close`) and a
  repository forked (function `fork`), as on GitHub [above](#a-pull-requests-review-on-github): the cursor is the
  number of Forgejo's next page, a pull request already closed or merged is done without a write and without a
  comment, a `comment` is posted first unless the token's account already posted the same text, a lost comment or
  close is `WriteOutcomeUnknown`, a lost fork answer is `WriteOutcomeUnknown` too, and an existing fork of the
  repository in the token's account, found among the upstream's forks (at most five pages of 50) under whatever name
  it bears now, is answered with `forked` false; an upstream with more forks than that is a failure, and with none
  found, a repository of the upstream's name in the account that is no fork of it is one too. The list asks Forgejo
  for newest created first by name (`sort=newest`), which Forgejo 17 was also recorded giving with no sort. The call
  does not wait for a new fork's contents; that Forgejo holds them when it answers the fork is not recorded. A
  repository Forgejo does not show is answered `NoSuchRepository` by the list and the fork.

What Forgejo's API cannot do:

- **It cannot** answer a comment in its thread, comment on several lines at once, propose a change or resolve a
  conversation.
- **So a reply, a `Post` with `opens` false, is answered `NotSupported` for the function `comment`**, and `Resolve`
  for `thread-resolve`, both without a request.
- **Refused with `NotInProfile` before any call**: a region over more than one line, a `suggestion`, and a reply
  document sent with `opens` true, naming `porelo/replyTo`.

#### Accounts, keys and repositories on Forgejo

The directory service answers reads about the instance's accounts, keys and repositories and changes nothing; each
call names the instance by its web address, as a review call does.

- **`profile`**: a person's profile, shown to a token alone; a call without one is `CredentialRefused` before any
  request. A name or an email address Forgejo does not show is absent.
- **`keys`**: a person's public Ed25519 keys they sign in with, as `ssh-ed25519 <base64>` without a comment. With a
  token the API lists them, 50 to a page, Forgejo's default maximum, and at most 2,000; without one the
  instance's key page of the person is read. The keys for commit signing
  are not listed: `keys:signing` is `NotSupported`.
- **`membership`**: an owner of the organization is `owner`, a person who may read it `member`, any other `none`.
  Without a login the token's own account is asked. A 404, for an organization Forgejo does not know or one the token
  may not see, is `NoSuchOrganization`; a token that lacks the scope says nothing of the person and is a failure.
- **`reach`**: how far the token goes for each need of founding a repository, from what Forgejo answers to a read of
  the token's permissions in the organization, the organization and the repository. A refusal is `missing` and, when
  Forgejo names the scope, names it as the permission; a read Forgejo grants is `ready` for `members` and `unknown`
  for the three that need a write; a 401 on the read of the token's own account is `CredentialRefused`, and any
  other failure is `unknown`.
- **`repositories`**: an organization's repositories, 50 to a page, each with the address a mirror was made from
  only when the repository is a mirror and that address is an absolute http or https one, without
  credentials. The cursor is the number of the next page.
- **`revision`**: the newest commit of a repository's default branch as a full commit id, or none for an empty
  repository.

`installation` is not served: Forgejo has no installations.

#### Deploy keys and new repositories on Forgejo

The administration service writes with the token as it does at GitHub, each write sent once and a lost answer
`WriteOutcomeUnknown`:

- **`deploy-keys`** lists a repository's deploy keys, adds one unless the repository holds that key already, and
  removes one by id; one already gone is done. Its pages ask 50, Forgejo's default maximum, so a list
  answered without paging headers is never cut short; a list of 2,000 keys or more is a failure, as on GitHub.
- **`repository-create`** makes an empty repository in an organization, with no initial commit and `main` as its
  default branch, private as asked, or answers the one already there.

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
- **`account`** answers whose a token is, as the Forgejo client reads the signed-in user: the account's id and login. A token Forgejo refuses,
  such as one of a deleted application, is answered `CredentialRefused`.

#### Token scopes for a review

| Scope | Needed for |
|---|---|
| **read:repository** | reading the pull request and its reviews |
| **read:user** | reading, since the facts name the account the token stands for |
| **write:repository** | writing a comment, opening the task's pull request |

A token missing a scope is answered `CredentialRefused`, any other refusal `Failed` with Forgejo's own words.
