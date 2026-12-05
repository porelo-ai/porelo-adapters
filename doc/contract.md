# Build adapter contract

`porelo-build-contract` is a published JUnit 5 test library that holds a build adapter to the questions, verdicts,
refusals and answer rules Porelo relies on. It knows nothing of a forge's wire format: every case is answered by the
adapter's own reader built on a fake of its forge client's interface, and the suite checks what reaches Porelo.

## Using the suite

1. Add `porelo-build-contract` with test scope.
2. Write a faked main in the adapter's test tree. Its `main(String[] args)` reads the case from `FakedCase.name()`,
   builds the adapter's reader on a fake of the forge client that answers that case, and runs it with
   `BuildMain.run(reader, args)`. The fake answers only calls that carry `FakedCase.token()` and name the instance
   `FakedCase.WEB` (a review call) or `FakedCase.API` (a build call).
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
  Porelo does.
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

## Review cases

Each published review case names its method, the forge whose adapter answers it, its parameters and the expected
answer or error; `{{web}}` in them stands for the instance's address. A case runs for an adapter of that forge whose
declared describe names the case's function: `read` for `PullRequest`, `PullRequestOf` and `Comments`, `thread-open`
for a `Post` with `opens` true, `comment` for one with `opens` false, `thread-resolve` for `Resolve`, `open` for
`OpenPullRequest`, `account` for `Account` and `sign-in` for `SignIn`. No answer or error may carry the token.

The cases for opening a pull request use the branch `porelo/t` and no title, each for GitHub by the suffix
`-github`:

| Case | The fake answers |
|---|---|
| `pull-request-opened` | none open; the pull request is opened once |
| `pull-request-open` | the one open from the branch; nothing is opened |
| `pull-request-refused` | the client's refused credential, answered `CredentialRefused` |

The cases for signing in and for the account a token stands for, each for GitHub and Forgejo by its suffix:

| Case | What it checks |
|---|---|
| `sign-in-<forge>` | the grant at the instance's own address, with the client id given; the forge is asked nothing |
| `sign-in-<forge>-no-client` | the same grant naming no client id when none is given |
| `sign-in-refused-<forge>` | the API's address given as the instance's, refused before any call |
| `account-<forge>` | the token's account id and login |
| `account-refused-<forge>` | a token the forge refuses, answered `CredentialRefused` |

What a forge's own answers look like, and how its client reads them, is proved in `porelo-forge-clients` against its
recordings; the adapters see only the clients' interfaces.
