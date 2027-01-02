# How the adapters answer

What the GitHub and Forgejo adapters answer, what they need from a token, and how each reads its forge. The
[overview](index.md) says how to install them; the [contract documentation](contract.md) gives the cases
every adapter is held to.

What each adapter serves is what its describe names; [what each forge offers](forges.md) sets it beside the calls
of GitHub, Forgejo, GitLab and Bitbucket Data Center:

| Adapter | Review functions | Build functions |
|---|---|---|
| GitHub | `read`, `open`, `comment` (a reply), `thread-open`, `thread-resolve`, `account`, `sign-in`, `list`, `close`, `fork` | `read-status`, `read-log` |
| Forgejo | `read`, `open`, `thread-open`, `account`, `sign-in`, `list`, `close`, `fork` | `read-status`, `read-log` |

| Adapter | Directory functions | Administration functions |
|---|---|---|
| GitHub | `profile`, `keys`, `membership`, `reach`, `reachable`, `installation`, `revision`, `host-keys` | `deploy-keys`, `repository-create` |
| Forgejo | `profile`, `keys`, `membership`, `reach`, `reachable`, `repositories`, `revision` | `deploy-keys`, `repository-create` |

| Adapter | Issues functions |
|---|---|
| GitHub | `read`, `unlisted`, `comments`, `labels`, `execute`, `attachments` |
| Forgejo | none: it serves no issues service |

Every service of both adapters takes a credential of kind `token`. A function an adapter leaves out, such as
`approve` and `merge` on both, `repositories` on GitHub, and `installation` and `host-keys` on Forgejo, is answered `NotSupported`
before its forge is asked anything. Forgejo also answers `NotSupported` for the function `keys:signing`, since it
lists no signing keys; the describe names `keys`, and the answer is decided per call.

A forge's successful answer of more than 32 MiB is refused before any of it is parsed, so a forge cannot make an
adapter hold an answer of any size. A job log is read by a call of its own, which the client reads to its end keeping
its last 1 MiB, of which the adapter keeps 64 KiB.

### What each adapter tells Porelo about its forge

Each adapter declares ten facts in its describe, so that Porelo shows and uses them without knowing the forge:
where the forge keeps CI definitions, which web host an API host answers for, where a person revokes an authorized
token, the path of its SSH key settings page, further hosts with the label Porelo shows for them, the paths of an
account's public keys and of a repository's deploy keys, the ref a pull request's head is fetched by, the user name git
sends with a token, and the forge's name to show.

| Fact | GitHub | Forgejo |
|---|---|---|
| CI paths | `.github/workflows/`, `.github/actions/` | `.forgejo/workflows/`, `.gitea/workflows/`, `.github/workflows/`, `.github/actions/` (Forgejo Actions also runs GitHub's) |
| API aliases | `github.com` answered by `api.github.com` | none: the API is under the instance's own host |
| Revocation hints | a phrase for client ids starting `Iv` (Authorized GitHub Apps), one for `Ov` (Authorized OAuth Apps), and one naming both for any other | one phrase for any client id: Applications, Authorized OAuth2 Applications |
| Key settings page | `settings/keys` | `user/settings/keys` |
| Known hosts | `githubusercontent.com` labeled `GitHub` | `codeberg.org` labeled `Codeberg` |
| Account keys page | `<login>.keys` | `<login>.keys` |
| Deploy keys page | `<owner>/<repository>/settings/keys` | `<owner>/<repository>/settings/keys` |
| Pull request ref | `refs/pull/<number>/head` | `refs/pull/<number>/head` |
| Git user name | `x-access-token` | `x-access-token` |
| Name to show | GitHub | Forgejo |

### What the adapters record

An adapter that serves sends spans, measures and log lines to an OpenTelemetry collector, under the service name
`porelo-adapter-github` or `porelo-adapter-forgejo`: to the address its environment names in
`OTEL_EXPORTER_OTLP_ENDPOINT`, else to `http://127.0.0.1:4318`; `OTEL_SDK_DISABLED=true` turns it off. Without a
collector that answers, the adapter works as it does without one. `describe` asks no collector.

- **Each call** has a span, under the trace the call brings in its `traceparent` header.
- **Each request to the forge** has a span under its call, also one sent side by side with others: method, the path
  with its parameters named, status, duration, bytes, the repository or project once the forge confirmed it, and what
  the forge said of its rate limit. A request of the GitHub adapter's issues service also has the number of its try and
  the waits before it.
- **A request the GitHub adapter holds back** while a rate limit is known spent is an event on the span of the refresh
  it belongs to, else of the call, with the seconds left in `porelo.http.retry_after_seconds`; nothing is sent.
- **Each refresh of the GitHub adapter's cache** has a span with these keys:

| Key | What it says |
|---|---|
| `porelo.cache.refresh` | `hard` or `soft` |
| `porelo.cache.cause` | of a hard refresh: `empty` when no cache was held, `reload` when a person asked |
| `porelo.board` | the project's owner and number, `unknown` until GitHub answered for it |
| `porelo.cache.requests`, `porelo.cache.not_modified` | the requests of this refresh, and the 304 answers among them |
| `porelo.graphql.cost`, `porelo.cache.bytes` | the GraphQL points and the bytes of the answers |

- **Two measures of the cache**: `porelo.cache.refresh.duration` by refresh and cause, of those that succeeded, and
  `porelo.cache.file.duration` by `porelo.cache.file`, `read` or `write`.
- **Each log line** is printed to standard error whole, and sent with its call's trace.
- **A review, directory or administration call a forge failed** is one record in the log: the contract's method, the
  answer, and every failure that stood behind it with its class and the forge's words. Porelo keeps it, since most of
  the contracts' errors have no words. A record that would hold the lent token is withheld, and a refusal of the adapter's own is no record.

What never leaves the machine: a token, a title, a body, a comment, a column's name, a person's name but for the owner
of a repository or project, the ids a caller gave its commands, the full address of a board or an issue, and the words
of an error, the forge's own included. A log line that holds any of these is sent without them.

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
  permissions and the person's own access allow, on the repositories where the App is installed.
  [What an organization's own App needs](#what-an-organizations-own-app-needs) lists them.
- **How long it holds**: as the App's user-to-server token expiration says. With it on, a token holds eight hours
  and comes with a refresh token, which Porelo uses at the token URL; with it off, a token holds until it is
  revoked.
- **`account`** answers whose a token is, as the GitHub client reads the signed-in user: the account's numeric id
  and login. A token GitHub does not know is answered `CredentialRefused`.

### What an organization's own App needs

An App that serves every function needs all of these; one whose permission is left out loses the functions beside
it. Without *Issue Fields* or *Projects*, the first read of a board fails, and with it every view that rests on the
board and `execute`. The names are GitHub's, from its
[permissions required for GitHub Apps](https://docs.github.com/en/rest/authentication/permissions-required-for-github-apps).

| Permission of the App | Needed for |
|---|---|
| Repository, **Actions: Read** | a build: the runs, their jobs and the logs |
| Repository, **Administration: Read and write** | deploy keys, a new repository, a fork |
| Repository, **Contents: Read and write** | reading a branch, a commit and a merge base; Porelo's push |
| Repository, **Issues: Read and write** | issues, their comments, labels, sub-issues and blockers, and the organization's issue field values |
| Repository, **Metadata: Read** | the repositories an account reaches, a repository's forks; GitHub gives it to every App |
| Repository, **Pull requests: Read and write** | a review, opening and closing a pull request, the comment it is closed with |
| Repository, **Workflows: Read and write** | Porelo's push of a change below `.github/workflows` |
| Organization, **Issue Fields: Read** | the organization's issue fields, such as its priority |
| Organization, **Members: Read** | `membership`, and `reach` for `members` |
| Organization, **Projects: Read and write** | a project's board: its fields, items, values and order |

GitHub names no App permission for the GraphQL interface the board is read and written through; *Projects* is the one
it names for the same data over REST.

**A right that is missing** is answered by each function in its own way:

| Function | Answer when GitHub refuses for want of a permission |
|---|---|
| a build | `CredentialRefused`, naming *Actions: Read* and *Contents: Read* |
| every review function but `account` | `CredentialRefused` |
| `account` | `NoAccount`: GitHub took the token but shows no account for it, as for an installation's |
| `membership` | `Failed`, "the token cannot see the organization's members"; for an installation's token that reaches a repository of the organization `none`, since the adapter takes it to see every member, so its App needs *Members: Read* for a true answer |
| `reach` | no failure: the need reads `missing`, with the permission's name |
| every other function of the directory | `CredentialRefused` |
| `deploy-keys`, `repository-create` | `CredentialRefused` |
| a view of the issues service | `CredentialRefused`; `ChangedSince` answers and names a repository whose issues GitHub refuses among the failed scopes, with `credentialRefused` |
| `execute` | when the quick check is refused, every batch `notWritten` with `credentialRefused`; when a write is refused, its command fails, with `credentialRefused` for a REST request and with `refused` and GitHub's words for a GraphQL change |

- **A refusal for single sign-on** is answered like a missing permission, with three exceptions: `account` answers
  `CredentialRefused`, `reach` answers `unknown`, and the directory's other functions but `membership` answer `Failed`,
  "GitHub wants the token authorized for SSO".
- **What GitHub hides instead of refusing** is a 404 and answered as not found, such as `NoSuchRepository`, and by
  `reach` as `unknown`. An organization whose issue fields GitHub answers with a 404 is read as one that has none.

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
  when it was opened, in UTC to the second. A part GitHub does not say is left out. Where the fork a
  head branch lay in is gone, the owner is left out. Facts of such a pull request that is merged or closed name the
  base repository, which keeps its head commit; an open one is answered `Failed`, since no branch is left to review.
  This holds for Forgejo too. A `body` and a close's `comment` are held to the text
  rules of a posted document, at most 65,536 characters (Unicode scalar values) each, as the `Review` contract states for them
  and for each message of Post's document; the adapter does not check the 1 MiB that contract names for a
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
  at most 100 results and 1 MiB a page. A thread is named by its first comment's REST ID. On both forges, a cursor
  that does not have the adapter's own form is refused as `cursor` before the forge is asked; a fault of the adapter's
  own while it writes a page is `Failed`.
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
- **An outdated thread**, one whose lines changed since it was written, is carried with its replies and its resolved
  state, each result marked `porelo/outdated`. Its lines and `porelo/originalRevisionId` are the ones its first comment
  was written on, never today's. A reply to it goes into the thread like any other.
- **Left out, the page still `complete`**: a comment on a whole file, which profile 2 has no place for.
- **Held, with the page saying `partial`**: every other comment that cannot be carried whole, such as a span over 100
  lines, a text over 8192 bytes or with a character the profile refuses, an outdated thread without usable original
  lines or commit, or a comment GitHub lists that no thread names.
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
- **`host-keys`**: the SSH host keys GitHub publishes in its meta answer, each as `<type> <base64>`, asked without a
  token. An instance that publishes none is an empty list; a key of another form, like any failure, fails the call.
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
- **`reachable`**: the repositories the token's account owns, collaborates on or reaches through an organization, 100
  read at a time, each with its full name, https and ssh address, default branch, whether it is private and whether
  the token may push, which is absent when GitHub does not say. GitHub names a default branch for an empty repository
  too. A search keeps the full names that hold it, case ignored; it is applied to each page read, so a page may hold
  fewer repositories or none and still carry a cursor, the number of the next page. It takes a person's token: one
  GitHub refuses, as it does an installation's, is `CredentialRefused`, never an empty list.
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

The issues service (the contract `Issues 3.0`, of commands and views) reads and writes GitHub's issues and
the boards of its projects (Projects, the second version), with the token lent for each call. Its functions are
`read`, `unlisted`, `comments`, `labels`, `execute` and `attachments`; `read` answers the views `Schema`, `WholeBoard`,
`Reload`, `Issues` and `ChangedSince`. The adapter knows nothing of the planner's stories or stages: it answers GitHub's issues as the
interface's plain issues, and a field's options in GitHub's own words.

- **An issue's names** on a board of `acme`, for issue 502 of `acme/app`: its `ref` is `app#502`, its `sortKey`
  `app#0000000502`, its `shortName` `#502` and its `mention` `acme/app#502`. A repository's name is in lower case in
  all of them. An issue of another owner keeps the owner in `ref` and `sortKey`, such as `other/repo#12`; so does one
  whose repository's name does not start with a letter or a digit or holds two dots in a row, such as
  `acme/.github#3`. A name in any other form, `acme/app#502` among them, is no issue. Inside, and in its copies on
  disk, the adapter keeps GitHub's full name.
- **A board** is a project's address,
  `https://github.com/orgs/<org>/projects/<number>`; a scope is a repository's address. Every issue is made the same
  way whichever view read it, so its version is the same in every view. A version covers the issue's content alone,
  its own parts and its board fields, never GitHub's update time: a comment moves that time but no time of the board,
  so a version holding it would change unseen by `ChangedSince`. An issue's `created` is GitHub's `createdAt`, taken
  from its REST reads and from the answer that made it, so an issue the adapter made carries it at once; it moves no
  version, and an issue outside the board's repositories, which only GraphQL reads, carries none. An issue's children are answered in GitHub's order
  of its sub-issues, as the last read or write gave it, a child that order does not name yet after them by reference;
  its version counts them in sorted order, as its assignees, labels and blockers, so a reorder alone moves no version
  but is told as a change. Its children and blockers name only issues an answer can hold: a closed issue in the
  board's repositories that is no item, as one whose item was archived, is left out of both, while an open issue that
  is no item and an issue outside those repositories stay, in an answer from the cache and in one a write reads from
  GitHub alike, so the issue has one version. When such an issue's item goes or comes back, its parent
  and the issues it blocks are told as changed, with their versions moved. A version of an earlier
  form names no part as unchanged.
- **The schema** names the most GitHub takes: a title of 256 characters, a body and a comment of 65,536, 100 issues
  below a parent, 50 blockers and 100 labels of an issue, and 50 characters of a label's name; and the ten labels
  GitHub gives a new repository, whatever defaults an organization has set of its own. The priority is the single select `Priority`, the project's own or else the organization's
  issue field, as a write to that name chooses it: its option `Urgent` stands for Highest, and `High`, `Medium` and
  `Low` for themselves, each only where the field has it; none stands for Lowest. A value passes as its option's name.
- **Attachments** are taken on github.com alone: only there does the schema name `limits.attachment`, and a board of
  another instance answers both calls `NotSupported` before GitHub is asked. Files pass by their path, never in a
  message: a path is absolute and normal, no link lies on the way, nothing below `/proc`, `/sys` or `/dev` is touched.
  Neither call takes the board's turn, so polls and writes go on beside it.
  - `Attach` uploads a PNG, JPEG, GIF, SVG or MP4 file of at most 10,000,000 bytes for the issue's repository and
    answers its address; any other type is refused before GitHub is asked, naming the types taken. The issue is not
    changed: the caller links the address in its text. An upload is never sent again by itself; when its answer is
    lost, the call says that the outcome is unknown.
  - `Fetch` downloads an attachment into a new file only its owner reads, which appears under its name once it is
    whole. It takes only an address of GitHub's attachments that the issue's body, read from GitHub at that call,
    links outside code and comments; code marked by indentation alone counts as text. An image holds at most
    10,000,000 bytes, any other file 25,000,000. GitHub gives an uploaded file out only where its page shows it: an
    image as an image link, a video's link alone in its paragraph. A file attached on GitHub's own page is fetched
    from a public repository and refused in a private one, since GitHub serves it there only to a signed-in browser.
    When the cache knows of the link and GitHub's read does not show it yet, `Fetch` looks again for at most 60
    seconds. The folder must lie on a file system that knows hard links.
- **The views.** `WholeBoard` answers the board's items in the project's order, then the open issues of its
  repositories that are no items, then the issues outside those repositories that an item waits on; `onBoard` tells
  them apart. It answers from the cache alone and asks GitHub nothing, after a restart from the cache's file too; on a cache that holds nothing it is the call that fills it, with a hard refresh.
  `Reload` answers the same after a hard refresh, for a reload a person asks for alone. `ChangedSince` answers what changed since a token across the same three, and the issues that left
  them. `Schema` answers the board's fields and `Unlisted` the open issues of the board's repositories that are no
  items. `Issues` answers named issues and the issues around them; one the cache does not hold, or one a write left
  unclear, is read from GitHub with the rest, a hundred a request. An issue whose item on the board is archived is
  answered as one with no item, whether the cache or a read from GitHub gives it, so it has one version; a move or a
  field write adds it to the board again, and GitHub answers that with its archived item restored. A named issue off
  the board carries in `archived` whether GitHub holds an archived item of it; since GitHub's list of items does not
  tell an archived item from a removed one, the named issues off the board cost one request per hundred, and naming
  only items of the board costs none. `Comments` reads an
  issue's comments and `Labels` a repository's labels from GitHub at each call, since the cache holds neither. A
  comment carries its address and how its author stands to the repository, as an issue does.
- **A call on an empty cache.** Only `WholeBoard` and `Reload` fill a cache that holds nothing. `Schema`, `Issues`,
  `Unlisted` and `ChangedSince` on it are refused with the failure `notLoaded`, and `execute` answers each batch
  `NotWritten` with it, each asking GitHub nothing: the caller reads `WholeBoard` and asks again.

#### The cache

Every view but `Comments` and `Labels` answers from a cache, so a poll of a quiet board costs GitHub only the quick
check and an adapter started anew answers without reading the board again.

- **One cache per project and credential**, kept in memory and in a file under
  `$XDG_CACHE_HOME/porelo/adapters/github/boards/` (the same folders in the home directory's cache folder when the
  variable is unset or not absolute). The file is named by a digest of the instance, the project and a digest of the credential,
  so another credential never finds it, and it holds no token. Its folder and the file are readable by their owner
  alone; the file is written whole under a temporary name and moved into place after each call that changed the
  cache's data. An issue read again as the cache holds it changes nothing, so a quiet poll writes no file. A file that is no regular file, readable by others, of another format or too large is deleted and read as
  none, one that cannot be read is read as none and kept, and why is logged in one line. At its first read the adapter
  deletes what the board copy of earlier versions left beside the caches, its files and folders, never following a
  link.
- **Each issue carries a cache time**: the time its last change entered the cache, from the adapter's own clock and
  never at or before a time already handed out, even when that clock stands still or goes back, also after a restart.
  A change token is `t1:<cacheId>:<ms>`, the cache's id and the latest cache time handed out, so a change that enters
  the cache after an answer always lies after that answer's token.
- **A read never puts the state before the adapter's own write back.** An issue or item read from GitHub whose
  `updatedAt` lies before that of the copy the cache holds leaves the copy held. For 60 seconds after each of the
  adapter's own writes, the time GitHub's reads are seen to catch up in, a read of a written issue or item that
  neither carries a later `updatedAt` nor shows the write is not taken either: a REST write and a link write leave
  GitHub's time as it was, and GitHub keeps whole seconds. A read that shows the write, or a later time, ends the
  window at once. This holds in a soft refresh and a hard refresh alike, so a read that begins after a write ended
  never answers the state before it.
- **`ChangedSince` answers the issues whose cache time lies after the token's.** A token from before the last hard
  refresh, of another cache or of another form is answered `whole`, never an error.
- **An answer costs linear time in the board's issues.** The cache keeps an index of each issue's children and of
  the issues by reference, built anew once after the issues changed, and finds no issue's neighbours by walking all
  issues; only steps that run once per call walk them all. Each issue's answer is kept and answered again while the
  issue, its item, the project's fields and the issues it names stay the same, so a whole board answered again builds
  only what changed, and the issues service writes and measures such an issue for the wire once.

#### The hard refresh

`Reload`, and `WholeBoard` on a cache that holds nothing, read the project anew: one quick check for the project's
time, its count of items and its fields, with the fields' own read only when the cache knows no project id yet or the
quick check holds part of the fields; every item with its values alone, naming its issue by id and repository only,
read side by side in ranges of GitHub's item filter by update time, and by repository where one day holds more
items than a range takes, cut from the times the cache holds, or from windows of 1, 2, 4, 8 and 16 days back on a
cache that holds nothing, with the first range open below and the last open above; beside them the items' times
alone, read whole, which set the project's order and which items it holds, an item no range answered, or one a range
answered older than its time, read by its issue's id; every issue of the repositories its items lie in, open and
closed, by REST, each repository's list begun as soon as an item first names it, and the organization's issue field
definitions; the blockers and sub-issues of every issue whose REST counts name any, a hundred issues a request, begun
as soon as the lists have named a hundred; then the parents and blockers that lie outside those repositories. At
most six reads run at once beside the caller's own, at most five of them GraphQL reads, so one is always left to
the lists; with the times' read on the caller, six GraphQL reads at most, far within the hundred requests at once
GitHub allows. Each repository's mark, its newest issue time and count of
open issues, is taken from its list as read. The project's time is read before the items, so a change made during the
read moves it past the cache's and the next soft refresh reads that change. The cache is replaced whole only when
every read succeeded, and it starts a new cache id, so every token handed out before is answered `whole`. Each hard
refresh is logged in one line with its project, its length and its cause. Once one of its reads has failed, no other
read of the refresh sends a further request: no further page of an item range, a repository's list, the items' times,
an item's values or an issue's blockers and sub-issues, no further batch of issues read by id, and no smaller request
in place of one GitHub found too costly; requests already sent end on their own, and the refresh answers the first
failure. Once loaded, the cache is the source: every other view answers from it alone, `WholeBoard` and `Schema`
included, so a caller that asks `WholeBoard` and then `Schema` reads the project from GitHub once, and an adapter
started anew answers `WholeBoard` from its file without a request. GitHub is asked only by the soft refresh, which
runs for `ChangedSince` and as one quick check before a batch is executed.

The forge client alone sends a read again, for every service of both adapters: one whose connection was lost or that was
answered with a server error is tried at most four times, 1 s, 2 s and 4 s apart, as long as the call's deadline
allows, and each failed try that is followed by another is logged in one line with the forge's words and counted among
the call's requests. A wait the forge names is kept when it is longer, up to 60 s. A read that ran into its time limit, a
query GitHub found too costly and a refusal for the rate are not sent again by the client, a download never is, and a
write is never sent again blind.

#### The soft refresh

`ChangedSince` first asks one quick check, a GraphQL look at the project's time, its count of items and its fields,
each repository's newest issue time and count of open issues, and the times of the issues outside the repositories;
it asks in as many requests as GitHub's limits on repositories and issues need. Then it reads only what moved:

- **A repository whose newest issue time moved** is read through GitHub's REST list of issues changed since the
  newest time the cache saw.
- **A repository whose count of open issues still differs** from the cache's has its open issues' ids read; an open
  issue the cache holds that is not among them leaves.
- **A repository new to the board**, the first of whose issues became an item since the last whole read, is taken into
  the quick check at the next soft refresh and its list of issues read whole, whoever put the issue there.
- **A moved project time** reads only the times of the items GitHub's item filter finds changed since the day of the
  cache's project time, then by id, a hundred a request, the values of those newer than the cache's or not held; every
  other item of the day costs only its line among the times. Since the cache keeps no time from a write's answer, the
  adapter's own written item is among the newer ones and costs one small read by id. An item the filter shows at or
  after the moved time explains it, the adapter's own written item too. While the moved
  time lies within a minute of GitHub's answer, the time held stays, so the next soft refresh asks the filter again,
  since the filter lags behind a change and may not show another one yet. Past that minute, a filter that shows no
  item never means nothing changed: every item's time is read once. No soft refresh waits for the filter.
- **An item the adapter itself put on the board** is counted as its write or the next read of its issue by id brings
  it, so it needs no read of every item. Until GitHub has shown it, a minute at most, GitHub's count may lack it and no
  read of GitHub's without it takes it off the board. While the count lacks one the project time held stays, so an item
  somebody else removed meanwhile is found once GitHub showed the adapter's own or that minute is over; an adapter that
  goes on putting issues on the board while GitHub's lists lag may show such an item until a minute after the last one.
  GitHub's count may follow its lists by some seconds, so an item they show is taken as uncounted for ten seconds. This
  minute is not stored: a restart within it costs one read of every item's time.
- **Every item's time** is read instead, and the items whose time differs are read with their values, when the count
  of items fell or does not add up with what the filter brought, or a week passed since the items were last compared
  whole.
- **Fields read differently** read every item anew: setting a field's options anew gives every option a new id and
  empties every item's value of that field, and no change to a field moves the project's time.
- **An issue outside the repositories whose time moved** is read again by its id, and so is every issue a write left
  unclear.

A change that moves no version, such as a comment or GitHub's time alone, is kept without a new cache time and so is
not told. A time that lies within ten seconds of GitHub's answer is not taken as a mark, since a change in the same
moment may not show yet, so the next soft refresh reads that part again. A repository GitHub refuses is answered among
the failed scopes, keeps its marks and is read again at the next soft refresh. A failing quick check fails the call
and leaves the cache as it was.

#### Writing

`execute` carries out the batches of one call in this order:

1. **The cache is brought up to date** with a soft refresh, so each batch is checked against the board as it is; a
   cache that holds nothing answers every batch `NotWritten` with `notLoaded` and sends nothing.
2. **Each batch's expectations are checked against the cache.** A batch whose check fails is answered `Conflict` and
   nothing of it is sent. An issue whose parent, children or blockers a command sets, and every issue such a command
   names, is read from GitHub first, since a link moves no time GitHub shows; so is an issue the cache does not hold.
3. **The writes are sent**: one REST request per issue created; one REST update per issue whose open state, assignees,
   labels, type or organization issue fields change; the GraphQL item changes of all batches (texts, board values,
   column, rank, links, comments), several mutations side by side; one REST request per other comment and per label
   change. Labels are created, updated and deleted by the commands `CreateLabel`, `UpdateLabel` and `DeleteLabel`.
4. **What GitHub saved is laid into the cache** from the commands and GitHub's answers, with no read back. Each
   written batch answers every issue it changed as the cache then holds it, the parent a moved child left included.

An answer that leaves unclear whether a change stands reads the issues concerned once, together: a change that stands
is saved, one that is missing is sent once more, and what stays unclear is answered `Unknown` and its issue read again
at the next refresh. A rank, which no read of an issue shows, is sent once more without a look. A value GitHub refuses
is answered failed and not sent again. A failure before the first write answers every batch `NotWritten`; after it,
each command is answered as it stands.

An issue or comment whose answer never came is looked for in GitHub's lists since the request was sent: the same text,
by the token's account, and not already told to another write of this process. The adapter looks, waits 10 seconds,
looks again, sends it once more, waits and looks a last time; it never sends a third one. One match counts as made and
its batch goes on. With several matches, or when GitHub does not tell whose the token is, nothing more is sent: the command is `Unknown` with the references in
`matches`, for a person to choose. `lookedUp` says that this ended without a certain answer; it is false when the time
ran out or GitHub did not answer the lookup. One writing request may take 20 seconds, under `limits.services`, so that
time is left for the lookup.

The issues a batch answers are never older than its commands. Where GitHub answered no item, as in a batch with a
comment, the column and fields come from the commands themselves; an issue whose state after the write nothing tells,
such as one just ranked, is left out of the answer.

A field the project lacks, such as Priority, is the organization's issue field. It is set by the issue's one REST
update from the definitions and values the cache holds, every other value the issue holds sent back as it stands,
since GitHub replaces them all; a value the issue holds that cannot go back as it stands refuses the change rather than
clearing it, and the values the issue then holds are laid into the cache. A field name or option the cache does not
know reads the organization's definitions once more before it is refused; a column, field or option of the board the
cache does not know reads the board's fields anew. An issue of another organization than the project's is checked
against that organization's definitions, read for the call, and read again at the next refresh.

Each board has a line of its own to the one adapter process, so a call waits only for earlier calls of its own board,
and a line that breaks off ends neither the process nor another board's call. The pace toward GitHub is shared by every
board of a token. `execute` takes the longest time a call may last, counted from its arrival, the wait for the board
included: when it ends nothing more is sent, and each command is answered as done, `NotSent` or `Unknown`. A write
whose time is over before its turn answers `NotWritten` and sends nothing. Every other call ends after 300 seconds. The
caller waits 30 seconds longer than the call's time before it gives the line up.

`execute` never throws once its batches are sent: a batch whose result did not arrive has every command `Unknown`,
and the caller reads before it writes again. Porelo's side, the installed tracker, reaches the adapter through
Porelo's installed service, which starts the adapter again when its process ended. A call asked with `more` takes at
most 1024 replies, one call at a time per line; while the tracker works the adapter sends a reply of nothing new
at least every 10 seconds, so a read or batch of any length never waits longer than that for a reply. A result too
large for one reply is sent without its issues, then with its failures' words cut; a reply never holds the lent
token. The adapter process keeps GitHub's rate limit between calls: while the limit is spent it answers `RateLimited`
with GitHub's wait before asking anything. A write GitHub refuses for its rate without naming a wait holds every
request for one minute and the writes for 1, 2, 4, 8, 16, 32 and then 60 minutes, until GitHub takes a write, whole or
in part; reads go on after the first minute, and none of them shortens the wait of the writes. A read refused that way
has a count of its own, which any answer ends. The adapter spaces the content it creates as GitHub asks: at most 80 in any
minute and at most 500 in any hour for each token at each instance. An issue, a comment and an uploaded attachment
count, each comment of a request that carries several; GitHub publishes no list of what it counts. A write that would
wait too long for room is not sent and answered `RateLimited` with the wait and the limit that set it. The token never
follows a redirect: GitHub's clients refuse an HTTP client that follows one, so the token never leaves GitHub. No
token appears in a log line or a failure.

Each call of `execute` on a board writes one log line, `github write:`, with the board's address, its counts of
batches and commands, the milliseconds it waited for the board, looked for changes, wrote (`paced` is the part it held
writes back to keep GitHub's pace, added up over writes sent side by side), looked up unclear answers and spent on the
rest, their total, and how many requests GitHub answered with which status, `none` for those without an answer; it
holds no text of an issue.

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
  directory beside the public certificate roots. On Linux and macOS an absolute `XDG_CONFIG_HOME` selects that
  directory instead of the default in the home directory. On Windows it is `%APPDATA%\porelo\ca-certificates.pem`; an
  `APPDATA` that is missing or no absolute path stops the adapter with the reason.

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
  the `Review` contract states. A list of open pull requests without its count is read for at most ten pages.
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
  file, side and lines as the thread's first one counted as its reply. A thread is named by its first comment's ID
  and reads resolved when Forgejo shows who resolved it. A pending review is the reading account's own and is left
  out; a comment that names both sides, or neither, is left out and the page says `partial`.
- **One released comment on one line or several**, written as one review with exactly one call and never repeated: when
  Forgejo's answer is lost or cannot be read, the answer is `WriteOutcomeUnknown`, and Porelo decides. A comment on
  several lines needs Forgejo 16 or later, since an older one takes it and silently keeps its first line alone; the
  adapter asks the instance's version before it writes one, and only then. A version it cannot get for now, such as
  from an instance that does not answer, is answered as that failure, since asking again may do. Forgejo itself limits
  how many lines a comment spans, by default to 50. A comment Forgejo refuses, which it does only before it writes
  one, is `NotInProfile`: naming the region for more lines than it allows, and the result for any other reason.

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

- **It cannot** answer a comment in its thread, propose a change or resolve a conversation.
- **So a reply, a `Post` with `opens` false, is answered `NotSupported` for the function `comment`**, and `Resolve`
  for `thread-resolve`, both without a request.
- **Refused with `NotInProfile` before any call**: a `suggestion`, and a reply document sent with `opens` true, naming
  `porelo/replyTo`. **Refused with it before any write**: a region over more than one line, for a Forgejo below 16 or
  one that answers no readable version, naming the region.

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
- **`reachable`**: the repositories the token's account reaches, with the fields, the search and the cursor as on
  GitHub, but 50 read at a time, Forgejo's default maximum. An empty repository carries no default branch, and a repository whose visibility Forgejo
  does not say fails the page.
- **`repositories`**: an organization's repositories, 50 to a page, each with the address a mirror was made from
  only when the repository is a mirror and that address is an absolute http or https one, without
  credentials. The cursor is the number of the next page.
- **`revision`**: the newest commit of a repository's default branch as a full commit id, or none for an empty
  repository.

`installation` is not served: Forgejo has no installations. Neither is `host-keys`: Forgejo publishes none.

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
- **Its describe names the same instances** as git addresses: `https://<host>/`, and `http://127.0.0.1:<port>/`,
  `http://[::1]:<port>/` and `http://localhost:<port>/` for a host's own Forgejo at any port, so Porelo takes a
  credential for such an instance; no other host is named over http. Such an instance gives no git transport, since
  Porelo's git takes only ssh and https addresses: the form serves the instance's lookup, its credential, and the
  directory and administration services, which take a repository's http address on the same host and port.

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
- **The scopes** asked are `write:repository write:issue read:user read:organization`: the review token's scopes
  below, and reading an organization a person joins, its owners and its repositories. Forgejo holds a signed-in token
  to them, so it changes no organization and makes no repository in one (`write:organization`). It may write every issue
  the person may; the adapter writes none but the comment a pull request is closed with.
- **An application the person has already authorized with other scopes** is refused by Forgejo with "a grant exists with
  different scope". The person takes the application away in Forgejo under *Settings*, *Applications*, and signs in again.
- **How long it holds**: Forgejo's access token holds for an hour by default and comes with a refresh token, which
  Porelo uses at the token URL without a client secret.
- **`account`** answers whose a token is, as the Forgejo client reads the signed-in user: the account's id and login. A token Forgejo refuses,
  such as one of a deleted application, is answered `CredentialRefused`.

#### Token scopes for a review

| Scope | Needed for |
|---|---|
| **read:repository** | reading the pull request and its reviews |
| **read:user** | reading, since the facts name the account the token stands for |
| **write:repository** | writing a comment on a line, opening and closing a pull request |
| **write:issue** | closing a pull request with a comment, which Forgejo keeps as an issue's |

**A scope that is missing** is answered by each function in its own way:

| Function | Answer when Forgejo refuses for want of a scope |
|---|---|
| a build, every review function but `account` | `CredentialRefused` |
| `account` | `NoAccount` |
| `membership` | `Failed`, "the token cannot see the organization's members" and Forgejo's answer; `CredentialRefused` when no login is given and `read:user` is missing |
| `reach` | no failure: the need reads `missing`, with the scope's name; without `read:user` every need reads `unknown` |
| every other function of the directory, `deploy-keys`, `repository-create` | `CredentialRefused` |

Any other refusal is a failure in the adapter's own words with Forgejo's answer behind them, such as
`Forgejo refused the request: HTTP 422 (quota exceeded)`; the client takes the token out of it.
