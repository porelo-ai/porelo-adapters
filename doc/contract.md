# Build adapter contract

`porelo-build-contract` is a published JUnit 5 test library that holds a forge adapter to the questions, verdicts,
refusals and answer rules Porelo relies on, for its build, review, directory, administration and issues services.
Every case is the same for every forge, so an adapter for a further forge takes the suite as it is. It knows nothing of a forge's wire format: every case is answered by the
adapter's own reader built on a fake of its forge client's interface, and the suite checks what reaches Porelo.

## Using the suite

1. Add `porelo-build-contract` with test scope.
2. Write a faked main in the adapter's test tree. Its `main(String[] args)` reads the case from `FakedCase.name()`,
   builds the adapter's reader on a fake of the forge client that answers that case, and runs it with
   `BuildMain.run(reader, args)`. The fake answers only calls that carry `FakedCase.token()` and name the instance
   `FakedCase.WEB` (a review, directory or administration call) or `FakedCase.API` (a build call).
3. Extend `org.fuin.porelo.build.contract.AdapterContract`; the subclass constructor calls
   `super(MyFakedAdapter.class, "forge-name")`. `declared()` returns the `AdapterDescription` the adapter must
   describe, which a test of its own passes to `AdapterDescribeContract.check`; `expectedBuildAnswer(name)` returns
   what the adapter must answer for each build case on its fake: the head's commit, `null` for an absent branch, the
   `Build`, or the `BuildRefused` with the reason and retry time; `serviceValues(name)` returns what differs at the
   forge in a case of the other services, as the next section says.

`JavaExecutable.write(directory, main[, properties])` is also available for tests that need an executable launcher.

## An adapter for a further forge

No case names a forge, and no file of the suite changes for a new one. The adapter's test tree brings three things:

1. **The describe.** `declared()` alone chooses the cases: each case whose function it names runs, no other. A test of
   the suite fails with the name of every described function, of any service, that no case asks.
2. **A scene for each case that runs**: what the fake of the forge client holds, by the case's name. The tables below
   say what each scene must hold; the parameters and the expected answer in the case's `case.json` give the names,
   numbers and addresses. A scene states what the real forge would answer, and it holds what a wrong adapter would
   trip over, such as another owner's pull request from a branch of the same name.
3. **The values the forge decides**, from `serviceValues(name)`:

| Placeholder | What it stands for | Cases |
|---|---|---|
| `{{pulls}}` | the segment of a pull request's address before its number | all that name a pull request's address |
| `{{authorization}}`, `{{scopes}}` | the path a sign-in is granted at, and the scopes it asks for, which may be empty | `sign-in`, `sign-in-no-client` |
| `{{api}}` | the path of the forge's API, which is no instance's address | `sign-in-refused` |
| `{{members}}`, `{{administration}}`, `{{contents}}`, `{{workflows}}` | the forge's own name of each permission | `reach`, `reach-missing` |
| `{{board}}` | the path of a board's address | all of the issues service |
| `{{issue}}`, `{{otherIssue}}` | the `ref` of the scene's first and second issue, the id people of the tracker see | all of the issues service that name an issue |
| `{{missingIssue}}` | a `ref` in the tracker's own form that no issue has | `issues-named-missing` |
| `{{issueSortKey}}`, `{{issueShortName}}`, `{{issueMention}}`, and the same of `{{otherIssue}}` | the issue's other three names | all of the issues service that answer an issue |
| `{{comment}}` | the comment's address for a person | `issues-comments` |
| `{{file}}` | the path of a file without its leading `/`: the one to attach, holding `content`, or the one to fetch into | `issues-attach`, `issues-fetch` |
| `{{attachment}}` | the path of an attachment's address | `issues-fetch`; `issues-attach`, outcome `attached` |
| `{{capabilities}}` | what the tracker offers of what one may lack, a list | `issues-schema` |
| `{{limits}}` | the most the tracker takes, an object | `issues-schema` |
| `{{defaultLabels}}` | the labels the forge gives a new repository, a list | `issues-schema` |
| `{{priority}}` | the field of the priority and its options, an object | `issues-schema`, outcome `priority` |

Where the contract allows more than one outcome, the case lists them by name and `serviceValues(name)` picks one with
`outcome(...)`:

| Case | Outcomes |
|---|---|
| `sign-in`, `sign-in-no-client` | `device`: a code the person types; `browser`: a page that leads back |
| `profile-without-token` | `open`: answered; `refused`: `CredentialRefused` |
| `profile-refused`, `keys-refused` | `refused`: `CredentialRefused`; `token-unused`: answered, for a forge read without the token |
| `keys-signing` | `answered`; `unsupported`: `NotSupported` naming `keys:signing` |
| `reachable`, `reachable-search` | `named`: an empty repository has a default branch; `absent`: it has none |
| `comments-span` | `lines`: a thread over several lines keeps them; `last-line`: the forge holds the last alone |
| `comments-outside-profile` | `left-out`: a comment on a whole file is left out and the page is complete; `held`: the page is partial |
| `comments-outdated` | `marked`: the thread is marked outdated, with the commit it was written against; `unmarked`: the forge marks none |
| `reply-unknown-thread` | `sent`: the forge refuses the reply; `looked-up`: the adapter finds no such thread and sends none |
| `issues-schema` | `priority`: the board has a field for the priority; `no-priority`: it has none |
| `issues-attach` | `attached`; `unsupported`: `NotSupported` naming `attachments`, nothing sent, for an instance that takes none |
| `issues-fetch` | `fetched`; `unsupported`: as above |
| `post-lines` | `written`; `one-line`: `NotInProfile` naming the region, nothing written |

The suite fails a case for a value or an outcome that is missing, for one the case does not ask for, for a value
that is a placeholder itself, for one sent as part of an address that is no path, and for one sent alone, such as an
issue's `ref`, that is no name. `{{web}}`, `{{token}}`, `{{uuid}}`, `{{changes}}`, `{{opaque}}` and `{{message}}` are the
suite's own: the instance's address, the token, an identity, a change token of 1 to 64 letters, digits, `-` and
`_`, a version or token a caller only sends
back, and a message that carries no secret.

### The four names of an issue

An adapter gives each issue four names, and only `ref` is ever sent back to it:

| Name | What the adapter puts there | On GitHub, for issue 502 of `acme/app` | For an issue whose key is its id |
|---|---|---|---|
| `ref` | the id people see, unique, the same in every answer; a name in any other form is no issue | `app#502` | `NOMBA-502` |
| `sortKey` | a text that sorts the issues as people expect when compared character by character, so a number has leading zeros | `app#0000000502` | `NOMBA-0000000502` |
| `shortName` | the shortest form people use inside the project | `#502` | `NOMBA-502` |
| `mention` | how a commit message names the issue so that the tracker links it | `acme/app#502` | `NOMBA-502` |

## How a case runs

- **A fresh executable per case**: the faked main on the current test class path, the case named by the system
  property `porelo.contract.case` and the case's token in the environment variable `PORELO_CONTRACT_TOKEN`, never on
  a command line.
- **The process path is the real one**: `InstalledBuildReader` and `InstalledReviewReader` start it, speak
  `Build 4.0` and `Review 3.1` over HTTP on an owner-only Unix socket and hand the token over as Porelo does; a case
  of the review, directory, administration or issues service is sent as a plain `POST /<Contract>/<Method>` over the
  same socket, and its answer is held to its status, its headers and its body.
- **The target** of a build case is `https://forge.example/<repository>.git` at the API `https://forge.example/api/`,
  with a fresh token; the repository is `porelo-ai/porelo-frontend` unless the case names another.
- **Scratch files** lie under `target/` and are removed after each case.

## Build cases

`head`, `absent-branch`, `no-build`, `queued`, `running`, `passed`, `failed`, `cancelled`, `logs-none`,
`logs-failure`, `logs-all`, `log-tail`, `many-jobs`, `shared-logs`, `many-runs`, `triggers`, `action-required`,
`failed-tests`, `rate-limited`, `primary-rate-limited`, `credential-refused`, `no-repository` and `unreachable`.

The question, the verdict and the refusal reason of each case are fixed in the suite; the adapter's test gives the
values its fake leads to, and the suite holds the answer to them.

### What every case checks

- **The verdict or the `BuildRefused.Reason`** the suite fixes, and for a refusal the retry time the adapter's test
  expects; a refusal's detail never carries the token.
- **The head, runs and jobs** equal the expected answer, in forge order.
- **Queued, running and unknown answers have no jobs.**
- **At most `Build.MOST_JOBS` jobs**, each log at most `Build.TAIL` bytes, all logs together at most
  `Build.MOST_LOG_BYTES`.
- **The actual `triggers` answer** has at least two distinct run events and at least one job, and every job names
  a run of that answer by its ID.
- **The actual `failed-tests` answer** has at least one job whose result is `failure`, that names its failed tests,
  and whose page is an `https` address.

### What the adapter's fakes must cover

| Case | The fake answers |
|---|---|
| `many-runs` | more runs than `Build.MOST_RUNS` |
| `many-jobs` | more jobs than `Build.MOST_JOBS`, a failed one beyond the limit |
| `log-tail` | a log longer than `Build.TAIL` |
| `shared-logs` | tails that together exceed `Build.MOST_LOG_BYTES` |
| `triggers` | runs of more than one trigger |
| `action-required` | a run waiting for approval, answered unknown |
| `failed-tests` | a log whose test summary names failed tests |
| `rate-limited`, `primary-rate-limited` | the client's rate-limit failure, with and without a delay |
| `credential-refused`, `no-repository`, `unreachable` | the client's refused-credential, not-found and unavailable failures |

## The describe and functions left out

- **The describe** is held to what the adapter's test declares by the build API's own describe contract,
  `AdapterDescribeContract.check(executable, declared, scratch)` in `porelo-build-api`'s test jar, which each
  adapter's test calls: the `describe` mode and `Adapter 2.1` must both give the declared describe,
  and every optional function it leaves out must be answered `NotSupported` before any request.
- **`comment` and `thread-open` are checked each alone**: a `Post` carries `opens`, so a reply to an adapter that
  serves only new threads is answered `NotSupported` for `comment` before it reaches the adapter.

## Cases of the review, directory, administration and issues services

The cases of these four services lie in the contract module's resource folder
`org/fuin/porelo/build/contract/service/`, one folder per case, listed in its `cases.json`; `ServiceCase` reads them,
`ServiceProcess` runs each against a fresh executable and `ServiceExpectation` compares the answer.

Each published case names its method, the service it belongs to (`review` unless it says `directory`, `admin` or
`issues`), its parameters and the expected answer or error; `{{web}}` in them stands for the instance's address. A case
that says `withoutToken` is asked without a token, as the directory's `profile` and `keys` may be and `host-keys` is. A case runs for an
adapter whose declared describe names the case's function of the case's service. A case that sends a write names it in
`writes`, in order, and the suite holds the adapter to exactly those: the faked client reports each write it receives
with `FakedCase.wrote`, so `close-pull-request` is held to one `closePull`, a close that finds the pull request closed
already to none, and an open from a fork to one `createPull <owner>:<branch>`. The names are the suite's, whatever the
client calls the method: `resolveThread` and `changeIssue` among them. A comment is reported with where it goes and what
it says, as `openThread <path> new <line>: <text>` (`old` for a line of the old side, `<first>-<last>` for several
lines) and `reply <thread>: <text>`. Every case of `OpenPullRequest`, `Post`, `Resolve`, `Execute` and `Attach` lists its writes;
another case without `writes` leaves them unchecked. A case names a method of its own service, and only `Profile`,
`Keys` and `HostKeys` may say `withoutToken`. No answer or error may carry the token, nor may anything the adapter prints
or leaves in its configuration and cache folders; in `token-error` and the refusals of the issues service the client's
own words carry it.

| Service | Method | Function |
|---|---|---|
| review | `PullRequest`, `PullRequestOf`, `Comments` | `read` |
| review | `Post` | `thread-open` with `opens` true, `comment` with `opens` false |
| review | `Resolve`, `OpenPullRequest`, `Account`, `SignIn` | `thread-resolve`, `open`, `account`, `sign-in` |
| review | `PullRequests`, `Close`, `Fork` | `list`, `close`, `fork` |
| directory | `Profile`, `Keys`, `Membership`, `Reach` | `profile`, `keys`, `membership`, `reach` |
| directory | `Reachable` | `reachable` |
| directory | `Repositories`, `Installation`, `Revision` | `repositories`, `installation`, `revision` |
| admin | `DeployKeys`, `AddDeployKey`, `RemoveDeployKey` | `deploy-keys` |
| admin | `CreateRepository` | `repository-create` |
| issues | `Schema`, `WholeBoard`, `Reload`, `Issues`, `ChangedSince` | `read` |
| issues | `Unlisted`, `Comments`, `Labels`, `Execute` | `unlisted`, `comments`, `labels`, `execute` |
| issues | `Attach`, `Fetch` | `attachments` |

The cases for a pull request's threads. The scene holds two threads: comments 101 and 102 on line 12 of the new side of
`src/main/java/Gate.java`, open, and 201, 202 and 203 on line 4 of the old side of `doc/a b.md`, resolved:

| Case | The fake answers |
|---|---|
| `comments-lines` | the two threads |
| `comments-span` | the same with the first thread on lines 10 to 12, where the forge knows such a thread |
| `comments-pending` | beside them a comment its author has not submitted, which no answer shows |
| `comments-held-bidi`, `comments-held-zero-width` | comment 202 with a character that hides text: held back, the page partial |
| `comments-cut-off` | more than one call reads, the page partial |
| `comments-outside-profile` | beside them a comment on a whole file |
| `comments-outdated` | the first thread outdated, where the forge says so, its lines changed since it was written |
| `post-line`, `post-mention` | a new thread on line 10 written once, answered with its id 4467633645 |
| `post-lines` | a new thread on lines 10 to 12 |
| `post-suggestion`, `post-bidi`, `post-zero-width`, `post-general`, `post-file`, `post-other-pull-request` | nothing: `NotInProfile`, no write |
| `post-lost-answer` | the write's answer lost, `WriteOutcomeUnknown` |
| `reply`, `reply-outdated`, `reply-unknown-thread`, `reply-lost-answer` | a reply to thread 101 written once, the thread outdated in the second; a thread the forge does not know, `NoSuchThread`; the answer lost, `WriteOutcomeUnknown` |
| `resolve-open`, `resolve-already-resolved` | thread 201 open, resolved with one write; resolved already, no write |
| `resolve-unknown-complete`, `resolve-unknown-partial`, `resolve-lost-answer` | a thread not there; one that cannot be told from a cut read; the write's answer lost |
| `token-refused`, `token-error` | the client's refused credential; a failure whose words carry the token, which no answer repeats |

The cases for opening a pull request use the branch `porelo/t` and no title, and
the fork cases the same branch of the fork `forker`:

| Case | The fake answers |
|---|---|
| `pull-request-opened` | none open; the pull request is opened once |
| `pull-request-open` | the one open from the branch; nothing is opened |
| `pull-request-refused` | the client's refused credential, answered `CredentialRefused` |
| `pull-request-opened-fork` | opened from the fork `forker` with a title and a body; the create names `forker:porelo/t` |
| `pull-request-opened-renamed-fork` | opened from `forker` with no title: the subject read in the account's fork found among the upstream's forks under its new name |
| `pull-request-unforked` | `forker` holds a repository of the upstream's name but no fork of it: `Unreachable`, nothing read in it and no write |
| `pull-request-of-from` | the open pull request of `porelo/t` from the fork `forker`, found by owner and branch together |
| `pull-request-of-none` | an owner with no open pull request from the branch while another has one: neither an address nor a number |
| `pull-request-origin` | a pull request's facts with an approving review, who opened it, its branch, the owner of the head repository, its base branch and when |
| `pull-request-not-approved` | the same with no approving review, `approved` false |

The cases for signing in and for the account a token stands for:

| Case | What it checks |
|---|---|
| `sign-in` | the grant at the instance's own address, with the client id given; the forge is asked nothing |
| `sign-in-no-client` | the same grant naming no client id when none is given |
| `sign-in-refused` | the API's address given as the instance's, refused before any call |
| `account` | the token's account id and login |
| `account-refused` | a token the forge refuses, answered `CredentialRefused` |
| `account-no-account` | a token the forge takes but shows no account for, such as an app's installation token or one without the scope, answered `NoAccount` |

The cases for listing, closing and forking pull requests:

| Case | What it checks |
|---|---|
| `list-pull-requests` | one open pull request from a fork, its address, number, title, head commit, state and where it comes from |
| `list-pull-requests-fork-gone` | the same row whose fork is gone, the source owner left out |
| `list-pull-requests-refused` | the client's refused credential, answered `CredentialRefused` |
| `list-pull-requests-missing` | a repository the forge does not show, answered `NoSuchRepository` |
| `list-pull-requests-rate-limited` | a rate limit with a delay of 30 seconds, answered `RateLimited` |
| `close-pull-request` | an open pull request closed with one write, answered with nothing |
| `close-pull-request-missing` | a pull request the forge does not show, answered `NoSuchPullRequest`, no write |
| `close-pull-request-already-closed` | a pull request closed already, answered with nothing and no write |
| `close-pull-request-lost-answer` | a close whose answer is lost, answered `WriteOutcomeUnknown` |
| `close-pull-request-comment` | an open pull request closed with a comment: the comment is written, then the close |
| `close-pull-request-comment-posted` | the comment already said by the token's account, so only the close is written |
| `close-pull-request-closed-comment` | a pull request closed already is done with no write, the comment not posted |
| `close-pull-request-comment-lost-answer` | the comment's answer lost, answered `WriteOutcomeUnknown`, the close not sent |
| `fork` | a fork made into the token's account, answered with its address and `forked` true |
| `fork-existing` | the account's fork found there, answered with `forked` false and no write |
| `fork-renamed` | the account's fork found among the upstream's forks under another name, answered with its address, `forked` false and no write |
| `fork-missing` | a repository the forge does not show, answered `NoSuchRepository` |
| `fork-lost-answer` | a fork whose answer is lost, answered `WriteOutcomeUnknown` |
| `fork-rate-limited` | a rate limit with a delay of 30 seconds, answered `RateLimited` with `retryAfter` 30 |

The cases for the directory service:

| Case | What it checks |
|---|---|
| `profile`, `profile-missing` | a profile with its name and email address; a login the forge does not know, `NoSuchAccount` |
| `profile-without-token` | a profile asked without a token, answered or refused as the forge has it |
| `keys`, `keys-missing` | a person's Ed25519 keys without a token, as `ssh-ed25519 <base64>`; an unknown login, `NoSuchAccount` |
| `keys-signing` | the signing keys, or `NotSupported` naming `keys:signing`, decided per call |
| `profile-refused`, `keys-refused` | a token the forge would refuse on a profile or a key list |
| `membership`, `membership-refused` | an owner's role; a refused credential, `CredentialRefused`; a 403 that says the token lacks the permission to see the members is `Failed` and has no case |
| `membership-none` | a person who is no member, role `none` |
| `membership-missing-organization` | a 404, for an organization the forge does not know or one the token may not see, `NoSuchOrganization` |
| `reach` | one entry per need in order, with the forge's own permission names |
| `reach-missing` | a read refused for want of the permission, `missing` for that need alone |
| `reach-refused` | a 401 on the account read, `CredentialRefused` |
| `reachable`, `reachable-search` | the repositories the token reaches, a missing push right left out and an empty repository with a default branch or without one; only the full names that hold the search, case ignored |
| `reachable-second-page` | the page a cursor names: the one repository, `acme/last`, after a first page the scene fills at the size the adapter reads, with no cursor after it |
| `reachable-refused` | a refused credential, `CredentialRefused` |
| `installation`, `installation-none` | an installation token that sees a repository, `seesRepositories` true; one that sees none, false |
| `repositories`, `repositories-missing` | an organization's repositories, with a mirror's origin only for a mirror; an unknown organization, `NoSuchOrganization` |
| `repositories-second-page` | the page a cursor names, the last repository of 51, with no cursor after it |
| `revision`, `revision-missing`, `revision-rate-limited` | the newest commit as a full commit id; a repository the forge does not show, `NoSuchRepository`; a rate limit, `RateLimited` |
| `revision-empty` | an empty repository, answered with no commit |
| `host-keys`, `host-keys-none` | the SSH host keys the forge publishes, asked without a token; a forge that publishes none, an empty list |
| `host-keys-rate-limited`, `host-keys-unreachable` | a failure, `RateLimited` with its delay or `Unreachable`, never an empty list |

The cases for the administration service:

| Case | What it checks |
|---|---|
| `deploy-keys` | a repository's deploy keys with id, title, key and read-only flag |
| `deploy-keys-refused`, `deploy-keys-missing`, `deploy-keys-rate-limited` | `CredentialRefused`, `NoSuchRepository`, `RateLimited` with its delay |
| `add-deploy-key` | a key added with one write, answered with its id and `added` true |
| `add-deploy-key-existing` | the key held already, answered with its id and `added` false and no write |
| `add-deploy-key-lost-answer` | a write whose answer is lost, answered `WriteOutcomeUnknown` |
| `remove-deploy-key` | a key removed with one write, answered with nothing |
| `remove-deploy-key-already-gone` | a key the forge no longer has, answered with nothing after the one delete |
| `create-repository` | a private repository made with one write, answered with its https address and `created` true |
| `create-repository-existing` | a matching repository there already, answered with `created` false and no write |
| `create-repository-missing-organization` | an organization the forge does not show, `NoSuchOrganization` |

The cases for the issues service. The scene holds one board with the columns Todo and Done and the fields Estimate and
Note, issue 1 of `fixture-org/fixture-repo` on it in Todo, and issue 2 open off it. An adapter that keeps the board in a
cache has it read before the case, except where the table says otherwise; the suite gives each case a cache folder of its
own through `XDG_CACHE_HOME`:

| Case | What it checks |
|---|---|
| `issues-schema` | the board's columns, fields, scopes, abilities, limits, default labels and priority |
| `issues-whole-board`, `issues-reload` | the whole board with a token for the next question |
| `issues-reload-refused` | nothing read yet and a refused credential, `CredentialRefused` |
| `issues-named`, `issues-named-missing` | an issue named; one the tracker does not know, among the missing |
| `issues-changed-since` | a token the adapter never gave, answered with the whole board |
| `issues-unlisted`, `issues-unlisted-not-loaded` | the open issue off the board; a board not read yet, `NotLoaded` |
| `issues-comments`, `issues-comments-refused` | an issue's one comment with its address and its author's standing, `member`; a refused credential, `CredentialRefused` |
| `issues-labels`, `issues-labels-refused` | a scope's one label; a refused credential, `CredentialRefused` |
| `issues-execute` | a title set with one write, answered `written` |
| `issues-execute-conflict` | a version the caller never saw, answered `conflict` with no write |
| `issues-execute-refused` | a refused credential, the batch answered `notWritten` with `credentialRefused` as its reason and no write |
| `issues-attach` | the PNG file `plan.png` attached to issue 1 with one upload |
| `issues-fetch` | the attachment `plan.png` of 7 bytes that the text of issue 1 links, fetched into a new file |

A function an adapter's describe leaves out has no case: the build API's describe contract checks that it is
answered `NotSupported` before any request, as it does for the functions of every service.

What a forge's own answers look like, and how its client reads them, is proved in `porelo-forge-clients` against its
recordings; the adapters see only the clients' interfaces.
