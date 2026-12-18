# Build adapter contract

`porelo-build-contract` is a published JUnit 5 test library that holds a forge adapter to the questions, verdicts,
refusals and answer rules Porelo relies on, for its build, review, directory and administration services. It knows nothing of a forge's wire format: every case is answered by the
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
   `Build`, or the `BuildRefused` with the reason and retry time.

`JavaExecutable.write(directory, main[, properties])` is also available for tests that need an executable launcher.

## How a case runs

- **A fresh executable per case**: the faked main on the current test class path, the case named by the system
  property `porelo.contract.case` and the case's token in the environment variable `PORELO_CONTRACT_TOKEN`, never on
  a command line.
- **The process path is the real one**: `InstalledBuildReader` and `InstalledReviewReader` start it, speak
  `org.fuin.porelo.Build3` and `org.fuin.porelo.Review2` over an owner-only Unix socket and hand the token over as
  Porelo does; a case of the directory or administration service speaks `org.fuin.porelo.Directory1` or
  `org.fuin.porelo.Admin1` over the same socket.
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
  adapter's test calls: the `describe` mode and `org.fuin.porelo.Adapter1` must both give the declared describe,
  and every optional function it leaves out must be answered `NotSupported` before any request.
- **`comment` and `thread-open` are checked each alone**: a `Post` carries `opens`, so a reply to an adapter that
  serves only new threads is answered `NotSupported` for `comment` before it reaches the adapter.
- **Retired contract versions**: the version before each served one is neither described nor callable; the socket
  answers `InterfaceNotFound` and `MethodNotFound`.

## Cases of the review, directory and administration services

The cases of these three services lie in the contract module's resource folder
`org/fuin/porelo/build/contract/service/`, one folder per case, listed in its `cases.json`; `ServiceCase` reads them,
`ServiceProcess` runs each against a fresh executable and `ServiceExpectation` compares the answer.

Each published case names its method, the service it belongs to (`review` unless it says `directory` or `admin`),
the forge whose adapter answers it, its parameters and the expected answer or error; `{{web}}` in them stands for the
instance's address. A case that says `withoutToken` is asked without a token, as the directory's `profile` and `keys`
may be. A case runs for an adapter of that forge whose declared describe names the case's function of the case's
service. A case that sends a write names in `writes` the forge-client calls it makes, in order, and the suite holds
the adapter to exactly those: the faked client reports each write it receives, so `close-pull-request-<forge>` is
held to one `closePull`, a close that finds the pull request closed already to none, and an open from a fork to one
`createPull <owner>:<branch>`. A case without `writes`
leaves them unchecked. A case names a method of its own service, and only `Profile` and `Keys` may say `withoutToken`.
No answer or error may carry the token.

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

The cases for opening a pull request use the branch `porelo/t` and no title, each for GitHub by the suffix
`-github`, and the fork cases the same branch of the fork `forker`:

| Case | The fake answers |
|---|---|
| `pull-request-opened` | none open; the pull request is opened once |
| `pull-request-open` | the one open from the branch; nothing is opened |
| `pull-request-refused` | the client's refused credential, answered `CredentialRefused` |
| `pull-request-opened-fork-<forge>` | opened from the fork `forker` with a title and a body; the create names `forker:porelo/t` |
| `pull-request-opened-renamed-fork-<forge>` | opened from `forker` with no title: the subject read in the account's fork found among the upstream's forks under its new name |
| `pull-request-unforked-<forge>` | `forker` holds a repository of the upstream's name but no fork of it: `Unreachable`, nothing read in it and no write |
| `pull-request-of-from-<forge>` | the open pull request of `porelo/t` from the fork `forker`, found by owner and branch together |
| `pull-request-origin-<forge>` | a pull request's facts with who opened it, its branch, the owner of the head repository, its base branch and when |

The cases for signing in and for the account a token stands for, each for GitHub and Forgejo by its suffix:

| Case | What it checks |
|---|---|
| `sign-in-<forge>` | the grant at the instance's own address, with the client id given; the forge is asked nothing |
| `sign-in-<forge>-no-client` | the same grant naming no client id when none is given |
| `sign-in-refused-<forge>` | the API's address given as the instance's, refused before any call |
| `account-<forge>` | the token's account id and login |
| `account-refused-<forge>` | a token the forge refuses, answered `CredentialRefused` |
| `account-no-account-<forge>` | a token the forge takes but shows no account for (GitHub: a 403 on the account read, such as an app's installation token; Forgejo: a 403 for a missing scope), answered `NoAccount` |

The cases for listing, closing and forking pull requests, each for GitHub and Forgejo by its suffix:

| Case | What it checks |
|---|---|
| `list-pull-requests-<forge>` | one open pull request from a fork, its address, number, title, head commit, state and where it comes from |
| `list-pull-requests-fork-gone-<forge>` | the same row whose fork is gone, the source owner left out |
| `list-pull-requests-refused-<forge>` | the client's refused credential, answered `CredentialRefused` |
| `list-pull-requests-missing-<forge>` | a repository the forge does not show, answered `NoSuchRepository` |
| `list-pull-requests-rate-limited-<forge>` | a rate limit with a delay of 30 seconds, answered `RateLimited` |
| `close-pull-request-<forge>` | an open pull request closed with one write, answered with nothing |
| `close-pull-request-missing-<forge>` | a pull request the forge does not show, answered `NoSuchPullRequest`, no write |
| `close-pull-request-already-closed-<forge>` | a pull request closed already, answered with nothing and no write |
| `close-pull-request-lost-answer-<forge>` | a close whose answer is lost, answered `WriteOutcomeUnknown` |
| `close-pull-request-comment-<forge>` | an open pull request closed with a comment: the comment is written, then the close |
| `close-pull-request-comment-posted-<forge>` | the comment already said by the token's account, so only the close is written |
| `close-pull-request-closed-comment-<forge>` | a pull request closed already is done with no write, the comment not posted |
| `close-pull-request-comment-lost-answer-<forge>` | the comment's answer lost, answered `WriteOutcomeUnknown`, the close not sent |
| `fork-<forge>` | a fork made into the token's account, answered with its address and `forked` true |
| `fork-existing-<forge>` | the account's fork found there, answered with `forked` false and no write |
| `fork-renamed-<forge>` | the account's fork found among the upstream's forks under another name, answered with its address, `forked` false and no write |
| `fork-missing-<forge>` | a repository the forge does not show, answered `NoSuchRepository` |
| `fork-lost-answer-<forge>` | a fork whose answer is lost, answered `WriteOutcomeUnknown` |
| `fork-rate-limited-<forge>` | a rate limit with a delay of 30 seconds, answered `RateLimited` with `retryAfter` 30 |

The cases for the directory service, each for GitHub and Forgejo by its suffix unless it says one:

| Case | What it checks |
|---|---|
| `profile-<forge>`, `profile-missing-<forge>` | a profile with its name and email address; a login the forge does not know, `NoSuchAccount` |
| `profile-without-token-<forge>` | GitHub answers the profile without a token; Forgejo answers `CredentialRefused` |
| `keys-<forge>`, `keys-missing-<forge>` | a person's Ed25519 keys without a token, as `ssh-ed25519 <base64>` (GitHub reads the sign-in keys from the person's key page); an unknown login, `NoSuchAccount` |
| `keys-signing-<forge>` | GitHub lists the signing keys; Forgejo answers `NotSupported` naming `keys:signing`, decided per call |
| `profile-refused-forgejo`, `keys-refused-forgejo` | a token Forgejo refuses on a profile or a key list, `CredentialRefused`; GitHub reads both without the token, so it has no such case |
| `membership-<forge>`, `membership-refused-<forge>` | an owner's role; a refused credential, `CredentialRefused`; a 403 that says the token lacks the permission to see the members is `Failed` and has no case |
| `membership-none-<forge>` | a person who is no member, role `none` |
| `membership-missing-organization-<forge>` | a 404, for an organization the forge does not know or one the token may not see, `NoSuchOrganization` |
| `reach-<forge>` | one entry per need in order, with the forge's own permission names; GitHub takes the token's scopes from the client |
| `reach-missing-<forge>` | a read refused for want of the permission, `missing` for that need alone |
| `reach-refused-<forge>` | a 401 on the account read, `CredentialRefused` |
| `reachable-<forge>`, `reachable-search-<forge>` | the repositories the token reaches, a missing push right left out and Forgejo's empty repository without a default branch; only the full names that hold the search, case ignored |
| `reachable-second-page-<forge>` | the page a cursor names, the last repository of 51, with no cursor after it |
| `reachable-refused-<forge>` | a refused credential, `CredentialRefused` |
| `installation-github`, `installation-none-github` | an installation token that sees a repository, `seesRepositories` true; one that sees none, false |
| `repositories-forgejo`, `repositories-missing-forgejo` | an organization's repositories, with a mirror's origin only for a mirror; an unknown organization, `NoSuchOrganization` |
| `repositories-second-page-forgejo` | the page a cursor names, the last repository of 51, with no cursor after it |
| `revision-<forge>`, `revision-missing-<forge>`, `revision-rate-limited-<forge>` | the newest commit as a full commit id; a repository the forge does not show, `NoSuchRepository`; a rate limit, `RateLimited` |
| `revision-empty-<forge>` | an empty repository, answered with no commit |

The cases for the administration service, each for GitHub and Forgejo by its suffix:

| Case | What it checks |
|---|---|
| `deploy-keys-<forge>` | a repository's deploy keys with id, title, key and read-only flag |
| `deploy-keys-refused-<forge>`, `deploy-keys-missing-<forge>`, `deploy-keys-rate-limited-<forge>` | `CredentialRefused`, `NoSuchRepository`, `RateLimited` with its delay |
| `add-deploy-key-<forge>` | a key added with one write, answered with its id and `added` true |
| `add-deploy-key-existing-<forge>` | the key held already, answered with its id and `added` false and no write |
| `add-deploy-key-lost-answer-<forge>` | a write whose answer is lost, answered `WriteOutcomeUnknown` |
| `remove-deploy-key-<forge>` | a key removed with one write, answered with nothing |
| `remove-deploy-key-already-gone-<forge>` | a key the forge no longer has, answered with nothing after the one delete |
| `create-repository-<forge>` | a private repository made with one write, answered with its https address and `created` true |
| `create-repository-existing-<forge>` | a matching repository there already, answered with `created` false and no write |
| `create-repository-missing-organization-<forge>` | an organization the forge does not show, `NoSuchOrganization` |

A function an adapter's describe leaves out has no case: the build API's describe contract checks that it is
answered `NotSupported` before any request, as it does for the functions of every service.

What a forge's own answers look like, and how its client reads them, is proved in `porelo-forge-clients` against its
recordings; the adapters see only the clients' interfaces.
