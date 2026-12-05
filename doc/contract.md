# Build adapter contract

`porelo-build-contract` is a published JUnit 5 test library that holds a build adapter to the questions, verdicts,
refusals and answer rules Porelo relies on.

## Using the suite

1. Add `porelo-build-contract` with test scope.
2. Extend `org.fuin.porelo.build.contract.AdapterContract`; the subclass constructor calls
   `super(MyAdapter.class, "forge-name", Path.of("src/test/resources/recordings"), "token")`, and `declared()`
   returns the `AdapterDescription` the adapter must describe; a test of its own passes it to
   `AdapterDescribeContract.check`. A forge whose API is not at `/api/v3` on its origin
   overrides `reviewApiPath()`, as Forgejo does with `/api/v1`.
3. Give the main a `serve <socket>` command: the suite starts it on the current test class path.

`JavaExecutable.write(directory, main)` is also available for tests that need an executable launcher.

## How a case runs

- **A fresh adapter per case**, started with `InstalledBuildReader`, speaking `org.fuin.porelo.Build3` over an
  owner-only Unix socket.
- **A loopback HTTP server supplies the forge answers.** It binds only to `127.0.0.1`.
- **The target upstream** is `git@<web-host>:porelo-ai/porelo-frontend.git`, with a fresh token and the loopback API
  URL. The web host is `github.com` for GitHub and `forge.example` for Forgejo, independently of the replay API
  host. The no-repository case names `porelo-ai/no-such-repository-for-the-suite` instead.
- **Scratch files** lie under `target/` and are removed after each case.

### Fixed values

| What | Value |
|---|---|
| Branch | `main`; `no-such-branch-for-the-suite` for absence |
| Recorded failed commit | `e95e5cc23d1b979120b3ca160c40a32514f1bd8b` |
| Recorded passed commit | `3b29f5c2cb4f99760a92de863391ed1964e7f179` |
| No-build commit | forty zeroes |
| Generated cases | `0123456789abcdef0123456789abcdef01234567` |

## Cases and expectations

Each case has its own directory: `head`, `absent-branch`, `no-build`, `queued`, `running`, `passed`,
`failed`, `cancelled`, `logs-none`, `logs-failure`, `logs-all`, `log-tail`, `many-jobs`, `shared-logs`, `many-runs`,
`triggers`, `action-required`, `failed-tests`, `rate-limited`, `primary-rate-limited`, `credential-refused`,
`no-repository`, and `unreachable`.

The questions, verdicts, refusals and answer rules are fixed in the suite. Each recording directory also has
`expect.json` for values evidenced by that forge's answers; it cannot choose the rules.

### What every case checks

- **Head and job values** are compared with `expect.json` after their evidence is validated.
- **The case's verdict or `BuildRefused.Reason`** is required, and for `RATE_LIMITED` the recorded retry delay.
- **Queued, running and unknown answers have no jobs.**
- **Final jobs keep forge order.** When the list exceeds `Build.MOST_JOBS`, failed jobs are kept ahead of others;
  the returned list still follows the original order.
- **Runs:** every answer but an unknown one names each run of the commit with its name and result, the first
  `Build.MOST_RUNS` distinct runs in forge order, also while the build is queued or running; an unknown answer
  names none. Each run carries its forge trigger and positive integer ID when supplied.
- **Jobs and their runs:** each job names its listing run when that run is among the returned runs. A job list
  request's `/runs/<id>/jobs` path is evidence of that association; GitHub's `run_id`, when supplied, must agree.
  GitHub lists a run's latest attempt by default. At most `Build.MOST_RUNS` runs' jobs are requested, failed runs
  first; the returned jobs keep forge order.

### What single cases check

| Case | Requires |
|---|---|
| `many-runs` | more runs than `Build.MOST_RUNS`, on one GitHub page and on two Forgejo pages |
| `queued` | both outstanding runs |
| `triggers` | a push and a schedule on GitHub; a push and a pull request of one workflow on Forgejo; uses `porelo-ai/porelo-adapters` |
| `action-required` | an unknown answer; uses `porelo-ai/porelo-buildtools` |
| `failed-tests` | the seven tests in the complete recorded Maven summary and the job's HTTPS page; uses `porelo-ai/porelo-adapters` |
| `logs-none` | jobs without any logs and no log request; an attempted download is unrecorded and fails |
| `logs-failure` | exactly the failed jobs' logs |
| `logs-all` | every finished job's log |

### Logs and their limits

- **Each returned log is the exact recorded suffix**, limited to `Build.TAIL`.
- **When the kept tails exceed `Build.MOST_LOG_BYTES`**, each logged job gets at most an equal share of that budget.
- **The suite calculates these limits independently** of `Build`'s constructor.
- **Its boundary cases** require a source log over `Build.TAIL`, a failed job beyond `Build.MOST_JOBS`, and kept
  tails totaling more than `Build.MOST_LOG_BYTES`, respectively.

### Authorization

- **The subclass declares its exact scheme**: GitHub uses `"Bearer"`, Forgejo uses `"token"`.
- **Every API request carries exactly `Authorization: <scheme> <token>`.**
- **Every request to another origin omits Authorization**, an unrecorded request included.
- **Origins:** the replay uses `127.0.0.1` for the API and `localhost` for the other origin; scheme, host and port
  identify the API origin.
- **Diagnostics never print the token.**

## The describe and functions left out

- **The describe** is held to what the adapter's test declares by the build API's own describe contract,
  `AdapterDescribeContract.check(executable, declared, scratch)` in `porelo-build-api`'s test jar, which each
  adapter's test calls: the `describe` mode and `org.fuin.porelo.Adapter1` must both give the declared describe,
  and every optional function it leaves out must be answered `NotSupported` before any request. A describe that
  names a function the adapter does not serve, or leaves out one it serves, turns it red.
- **`comment` and `thread-open` are checked each alone**: a `Post` carries `opens`, so a reply to an adapter that
  serves only new threads is answered `NotSupported` for `comment` before it reaches the adapter. A document that
  disagrees with `opens` reaches it and is refused with `NotInProfile`; the Forgejo adapter's own test checks that
  over the socket with a loopback forge that must be asked nothing.
- **Retired contract versions**: the version before each served one is neither described nor callable; the socket
  answers `InterfaceNotFound` and `MethodNotFound`.

## Review cases

Each published review case names its method, the forge its exchanges were recorded on, its parameters and the
expected answer or error. A case runs for an adapter of that forge whose declared describe names the case's function:
`read` for `PullRequest`, `PullRequestOf` and `Comments`, `thread-open` for a `Post` with `opens` true, `comment`
for one with `opens` false, `thread-resolve` for `Resolve`, `open` for `OpenPullRequest`, `account` for `Account`
and `sign-in` for `SignIn`. Its forge is served over TLS at the
adapter's `reviewApiPath()`, and a write's recorded request body must equal the one sent.

The cases for opening a pull request were recorded with the branch `porelo/t` and no title given: the Forgejo ones on
the repository `core/probe`, the GitHub ones, named with the suffix `-github`, on the repository
`porelo-ai-test/foo-2`:

| Case | What it records |
|---|---|
| `pull-request-opened` | none open, the branch's newest commit read for the title, the pull request opened |
| `pull-request-open` | the one open from the branch found, nothing opened |
| `pull-request-refused` | a token that may only read, refused as `CredentialRefused` |

Each GitHub case records the same, as `pull-request-opened-github`, `pull-request-open-github` and
`pull-request-refused-github`; `adapters/github/src/test/record/record-github-pulls.sh` makes the recordings and
`convert-github-pulls.py` turns them into the exchange files.

The cases for signing in and for the account a token stands for, each for GitHub and Forgejo by its suffix:

| Case | What it checks |
|---|---|
| `sign-in-<forge>` | the grant at the instance's own address, with the client id given; no request reaches the forge |
| `sign-in-<forge>-no-client` | the same grant naming no client id when none is given |
| `sign-in-refused-<forge>` | the API's address given as the instance's, refused before any request |
| `account-<forge>` | `GET /user` answered with the token's account id and login |
| `account-refused-<forge>` | a token the forge refuses, answered `CredentialRefused` |

`adapters/github/src/test/record/record-github-sign-in.py` signs in at github.com with the device grant and
records the GitHub account case; `record-github-user.py` records the refused one with a token GitHub does not know.
Both put an invented account in place of the real one. `adapters/forgejo/src/test/record/record-forgejo-sign-in.py` records the
Forgejo ones in a Forgejo 17 pod: it signs in with the browser grant and PKCE as Porelo does, checks that the token
reaches what the adapter does and no more and that it renews, and records the refusal after the application is
deleted.

## Expected recording values

Every case directory requires `expect.json`. Only the following fields are accepted; a verdict, refusal, log
policy, size limit or alternative question cannot be supplied there.

### Head and refusals

- **`head`**: `head` is the SHA and `headFrom` its exchange and JSON pointer, for example
  `{"head":"068ad307633718a7b9fdaf5381f9b8d53c3b87ec","headFrom":"01.json#/object/sha"}`. The value pointed to
  must equal the full SHA.
- **Rate-limit refusals**: `retryAfter` is a nonnegative integer equal to the recorded `Retry-After` header. When
  that header is absent, the suite checks the 60-second fallback. GitHub's primary-limit recording exercises this
  fallback on purpose; Forgejo records an explicit 60-second header.
- **Absent branches and other refusals** use `{}`, since they supply no further answer values.

### Jobs

`jobs` lists **all** recorded jobs, those beyond the return limit included, in forge order; queued, running and
unknown cases use `[]`. Each job has `name`, `result`, `nameFrom`, `resultFrom` and, when the question asks for
that job's log, `log`:

```json
{
  "jobs": [{
    "name": "Build / Windows",
    "result": "failure",
    "nameFrom": ["01.json#/workflow_runs/0/name", "02.json#/jobs/2/name"],
    "resultFrom": "02.json#/jobs/2/conclusion",
    "log": "04.json"
  }]
}
```

- **`nameFrom`** holds body JSON pointers to strings joined with ` / `. Its last pointer names a `name` field of an
  object in a recorded job array. Forgejo's root job arrays use pointers such as `02.json#/0/name`.
- **`resultFrom`** points to a field in that same job object, whose value equals `result`.
- **Completeness:** array positions and exchange order agree with `jobs`, and every entry of each referenced job
  list is included exactly once, so a missing, invented, duplicated or reordered job cannot quietly redefine an
  expected answer.
- **JSON pointer components** support `~0` for `~` and `~1` for `/`.

Optional job fields come in pairs with their evidence:

| Field | Evidence | Rule |
|---|---|---|
| `run` | `runFrom` | names a recorded run's integer `id`; its value matches both `run` and the job list request path, while `nameFrom` still identifies the entry in that list. A job whose run falls outside the returned run limit expects no association. |
| `url` | `urlFrom` | GitHub: that job's `html_url`. Forgejo: the listing run's `html_url`, the expected address appending `/jobs/<index>` with the zero-based position the job's `nameFrom` evidences. The page satisfies the public HTTPS URL contract, and the reader keeps it only on the configured upstream's web host. URLs stay expected under every log policy. |
| `failedTests` | `failedTestsFrom` | see [Failed tests](#failed-tests); jobs without tests omit both keys |

### Runs

Every build case but an unknown one has `runs`, listing **all** recorded runs of every run list in exchange order;
an unknown case has no `runs` field.

- **Each run** has `name`, `result`, `nameFrom` and `resultFrom`.
- **`nameFrom`** points to the run's `name` (GitHub) or `workflow_id` (Forgejo).
- **`resultFrom`** points to a field of the same run: its `conclusion` once it has one, its `status` otherwise;
  Forgejo's runs have only `status`.
- **Optional fields** come in pairs: `event` with `eventFrom`, `id` with `idFrom`, each pointer naming that same
  run's `event` or `id` field.
- **An ID** is the positive integer written as decimal text without floating-point rounding; **an event** is one
  printable nonblank line of at most `Build.MOST_ID` code points.
- **An optional field absent or invalid** in the forge response expects absence in the adapter's answer; valid
  recorded metadata requires its expectation and evidence pair.

### Failed tests

- **`failedTests`** is a nonempty array of at most `Build.MOST_FAILED_TESTS` distinct names, in log order.
- **`failedTestsFrom`** is an array of the same size of line references: the response file name, `#line=` and a
  one-based line number in the exact response body the job's `log` names.
- **Each line** contains that test in a complete Surefire or Failsafe `Results:` block's `Failures:` or `Errors:`
  group, ended by `Tests run:`.
- **Ignored for evidence:** timestamps, ANSI colors and trailing carriage returns.
- **No test is supplied by** flakes, continuation lines, oversized lines, cut blocks, or display names without a
  class/method and line number.
- **The suite checks the bounded set** independently of the readers.

### Logs

- **`log`** names the exchange whose response body is that job's log, a blob response after a redirect included.
- **Failed tests' line references** refer to that body's kept bytes, so shortening a log requires recalculating
  its evidence line numbers. The reader examines only failed jobs' requested log tails, also under `all`.
- **A repeated exchange file** is referenced as `03.json#1`, the suffix being the zero-based position among its
  expanded exchanges; an ordinary file by its file name alone.
- **Only loaded exchanges can be referenced**: paths cannot escape the directory or substitute an unrelated local
  file.
- **Body files and generated bodies** are resolved by the replay before evidence is checked; no digest, generated
  expected bytes or job counts are fixed in the suite.
- **The complete log suffix and its length are compared**, so truncation cannot pass by keeping only a small end
  marker.

## Exchange files

Files are named `01.json`, `02.json` and so on, with numbers of equal width, and read in file name order. Each is
one JSON object:

```json
{
  "recorded": false,
  "method": "GET",
  "why": "This example shows a generated redirect.",
  "path": "/repos/porelo-ai/porelo-frontend/actions/jobs/71/logs",
  "status": 302,
  "headers": {"Location": "{{blob}}/log?sig=x"},
  "body": ""
}
```

- **Required:** `method`, `path` (with the exact query order), `status` and `headers`.
- **`host`** defaults to `api`; `"host": "blob"` marks a redirect destination.
- **Response header values** may contain `{{api}}` or `{{blob}}`, replaced by the ephemeral server URL on
  `127.0.0.1` or `localhost`, respectively.
- **Status `0`** closes the connection without an HTTP response; retries of that final exchange are allowed.
- **An unmatched request** gets HTTP 404 and fails the case with its method and path; unused exchanges also fail.

### Body forms

Exactly one is required:

| Form | Content |
|---|---|
| `body` | UTF-8 text; API JSON is an escaped string |
| `bodyFile` | bytes from a file inside the case directory, also after resolving symlinks |
| `bodyBytes` | 4 through 16,777,216 generated bytes, ASCII `x` ending in `END\n` |
| `bodyGenerated` | a list built from a template |

Generated bodies avoid committing large logs and make their kept end observable. A `bodyGenerated` example:

```json
{
  "kind": "github-jobs",
  "count": 60,
  "template": {"id": 1, "name": "leg {{id}}", "status": "completed", "conclusion": "success"},
  "lastConclusion": "failure"
}
```

- **`github-jobs`** gives `total_count` and `jobs`: it copies the reduced real job template, increments its
  positive integer `id`, substitutes `{{id}}` in its string values, and optionally changes the last conclusion.
- **`workflow-runs`** builds `workflow_runs` from a run template the same way; `totalCount`, at least `count`, sets
  `total_count` for one page of a longer list.
- **Counts** are integers from 1 through 256. Unknown kinds and invalid counts fail before the server starts.

### Repeated exchanges

A file may instead hold `repeat` and a nonempty `exchanges` array.

- **Expansion:** the server expands the exchanges in order for each integer from 1 through `repeat`, replacing
  `{{id}}` in their string values.
- **Bounds:** the same 1-through-256 bound applies, and nested repeats are refused.
- **Every expanded request is mandatory**; unused exchanges and token-boundary failures stay errors.
- **Example:** `shared-logs` uses one repeated redirect/blob pair instead of fifty per-job files, beside its run and
  generated job list.

## Recorded and generated cases

### Recorded GitHub exchanges

- **Marked** with `"recorded": true` and a `"source"` naming `github.com` and the day of the capture.
- **Kept as captured:** status, `content-type`, rate-limit headers and the log redirect, whose signed location is
  replaced by the double's blob URL.
- **JSON bodies keep only the fields the adapter reads:** `object.sha`, list `total_count`, run/job `id`, `name`,
  `status`, `conclusion`, run `event`, job `run_id` and `html_url`, and refusal `message`. Kept field values are
  unchanged.
- **Left out:** the repository probe's body becomes `{}`, because only its status is read; timestamps, commit
  metadata, steps and run URLs are omitted where the adapter does not read them.

### Where each case comes from

| Cases | Provenance and reason |
|---|---|
| `head`, `absent-branch`, `no-build`, `passed`, `failed`, `logs-failure`, `logs-none`, `credential-refused` | Recorded API responses; failure logs also use the recorded 302 and blob response. |
| `logs-all` | Recorded green run and all nine jobs; the green jobs' logs were not captured, so their redirects and log bodies are generated and marked as such. |
| `no-repository` | Recorded ref 404; the following repository confirmation was not captured and is explicitly generated with the same reduced refusal shape. |
| `queued`, `running`, `cancelled` | These states could not be captured on demand; generated run/job objects use exactly the reduced real objects' fields. |
| `rate-limited`, `primary-rate-limited` | Neither limit could be triggered on demand; generated refusal messages and headers exercise the two retry policies. The primary case omits reset to exercise the deterministic 60-second fallback. |
| `unreachable` | A closed transport has no HTTP response to record. |
| `many-jobs` | The real builds have nine jobs; a generated sixty-job matrix puts the failure beyond the first fifty. |
| `shared-logs` | Fifty generated logs exceed the 2 MiB total budget; the captures do not supply this boundary case. |
| `many-runs` | The real commits have at most three runs; sixty generated outstanding runs cross the fifty-run limit. |
| `triggers`, `action-required`, `failed-tests` | GitHub API captures keep the real repositories and values. The failure log keeps exactly its last `Build.TAIL` bytes; its signed redirect uses the replay blob placeholder. Forgejo's `triggers` and `failed-tests` are recorder output; its `action-required` example, a status Forgejo does not know, is generated until a capture exists. |
| `log-tail` | A deterministic long log exercises several read windows and exposes its kept end. |

### Generated files

- **Every generated file** carries `"recorded": false` and a one-line `why`, also where its API objects or header
  shapes came from a real response.
- **Repeated exchanges** inherit the enclosing file's provenance.
- **Generated log downloads** keep the real 302 API/200 blob shape and content types.

### Kept log bytes and secrets

- **`failed` and `logs-failure`** keep the final 69,632 bytes of the 383,260-byte public CI log: the expected 64 KiB
  tail plus a 4 KiB prefix.
- **`failed-tests`** keeps exactly the last 64 KiB of its log.
- **Each referencing exchange** gives byte counts and digests in `reduction`.
- **No credential or signed URL is kept**: the complete capture and the kept bytes were checked for `ghp_`, `gho_`,
  `github_pat_` and `Bearer `, and all four counts were zero.

## Recording Forgejo

### Running the recorder

The [Forgejo recorder](https://github.com/porelo-ai/porelo-adapters/blob/main/adapters/forgejo/src/test/record/record-forgejo.sh)
drives podman with Forgejo and forgejo-runner in one pod and a runner on the `host` label.

- **Needs:** podman, curl, Python 3, and access to the pinned Forgejo and runner image versions the script names.
  Real capture and job-page navigation require a podman host.
- **To record a new version**, update the image versions in that script and run it with an empty output directory
  under `target/`:

  ```sh
  bash adapters/forgejo/src/test/record/record-forgejo.sh target/forgejo-capture
  ```

- **Refuses** an existing pod or a nonempty output directory.
- **Cleans up** only the exact pod ID it created and its private scratch directory, also after an interruption,
  and exits nonzero if cleanup leaves either behind. The output is kept.
- **Takes several minutes**; that duration is an estimate.

### What it records

- **A repository with one workflow** listening for `push` and `pull_request`, a branch in it and that branch's pull
  request. It requires both completed runs and records both job lists.
- **A separate repository's failed job** echoes the seven-entry Maven result block; the runner needs no Maven.
- **The advertised `ROOT_URL` is `https://forge.example/`**, so the real run pages satisfy the public page contract;
  API calls and runner registration use the pod's internal HTTP service. The converter requires the advertised
  HTTPS host and the two measured trigger values rather than substituting them.
- **Pushes:** every workflow file present at a commit runs on push, and a later push cancels older pending runs, so
  the capture named `runs-ok` holds cancelled runs. The recorded all-success case comes from `runs-wait`, which
  completed after a runner became available. The long commit has a failure beside waiting and running workflows;
  its measured aggregate verdict is failure. Generated outstanding-only cases isolate the queued and running
  verdicts.

### What it writes

- **The capture** holds `index.txt` and each exchange's `.status`, `.headers` and `.body` files.
- **`recordings/triggers/` and `recordings/failed-tests/`** are written directly in the contract format, with
  `expect.json` and log-line evidence. Review them before replacing the generated examples in
  `adapters/forgejo/src/test/resources/recordings/`.
- **The converter maps only request repository names and commit selectors** to the suite's target; response IDs,
  events, page URLs, names, results, field values and log bytes stay real and unchanged.

### What a Forgejo recording keeps

- **The measured response status, content type, and every field the adapter reads**: branch `commit.id`, runs
  `total_count`, `id`, `workflow_id`, `status`, and job `id`, `name`, `status`, plus run `event` and `html_url`.
- **Shapes:** the jobs endpoint returns a JSON array, and logs return timestamp-prefixed plain text directly;
  generated job lists stay arrays.
- **Only the `message` field** tells an unexecuted job's log 404 from other 404s.
- **Repository confirmation** reads only the status, so its body is `{}`.
- **Marking:** exchange files use `"recorded": true` and a `"source"` naming `Forgejo 17.0.0 in podman` and the day
  of the capture. Generated limits, large matrices, long logs and transport failures carry `"recorded": false` and
  a `why`.
- **Sizes:** the fifty-log case exceeds the 2 MiB total log budget and the long-log case exceeds 2 MiB. The failed
  job's measured log keeps its last 69,632 bytes, with original and kept byte counts and SHA-256 digests in
  `reduction`.
- **Answers:** Forgejo uses its recorded head, workflow identifiers, ordered job lists and direct log bodies in
  `expect.json`, and passes the same questions and answer rules as GitHub with its declared `token` scheme.

For another Forgejo release, set `source` to the version and capture day actually recorded, review the response
shapes and statuses again, and keep uncaptured cases explicitly generated.

### Recording reviews

The review recorder,
[record-forgejo-reviews.sh](https://github.com/porelo-ai/porelo-adapters/blob/main/adapters/forgejo/src/test/record/record-forgejo-reviews.sh),
takes the output directory as its only argument.

- **What it sets up:** one Forgejo and a pull request with comments on both sides, a reply, a resolved conversation
  and a pending review.
- **What it writes:** `adapters/forgejo/src/test/resources/recordings/pull-request-reviews/`, with an `index.txt`
  naming each answer.
- **Token scopes it records:** a `read:repository` token reads the pull request and its reviews but is refused
  `GET /user` without `read:user`, and is refused a review write without `write:repository`.
- **Refuses** a response that holds one of its own tokens.
