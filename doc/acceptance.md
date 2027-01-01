# Testing against a real forge

Two scenarios run the installed adapters against a real pull request, one on GitHub and one on Forgejo. They live
in the module `acceptance`, are selected only by their tags `@github` and `@forgejo`, and need the kit
`porelo-acceptance-kit` that Porelo publishes. The default selection excludes both, and the failsafe plugin runs
only when `-Dit.test` names a test, as `-Dit.test=AcceptanceIT` below, so an ordinary `verify` runs neither. Once selected, a missing
variable fails the scenario instead of skipping it.

The Build on GitHub runs `@forgejo` on every push, pull request and tag, and never `@github`: a job of its own installs
the newest Porelo of the channel and the Forgejo adapter that Build made on its runner, starts the Forgejo there, and is
red unless exactly that one scenario ran and passed. A release is published only after it is green; a snapshot does not
wait for it. A start with `publish_only` runs no scenario.

## Testing the pull request conversation on GitHub

`pr-review-github.feature` runs the stub forge's reviewer scenario once against a real pull
request on GitHub, through the installed `github` forge adapter. It makes a private scratch repository in a test
organization, pushes a branch and opens a pull request from the machine running Maven, never through Porelo or a
task. The task's comment and both replies are released through the gate and read back from GitHub in order, and the
test identity's two answers in that thread must reach the next run.

The repository is deleted at the end, also
when a step fails. No approval is posted: GitHub refuses one on one's own pull request.

1. Install the `github` forge adapter into the suite's account on the machine; the scenario's adapter step fails
   with Porelo's own answer when it is missing.

2. Set two variables on the machine running Maven. The token reaches GitHub in a request header, git through its
   environment, and the account's Porelo-Vault as a credential for the instance `git@https://github.com/` through
   standard input.

   | Variable | Value |
   |---|---|
   | `PORELO_GITHUB_TEST_TOKEN` | A test identity's token that may create, push to, comment in and delete repositories of the organization |
   | `PORELO_GITHUB_TEST_ORG` | That organization's login |

3. Run the feature alone; a missing variable fails its first step, naming it.

   ```sh
   ./mvnw -B -s settings.xml -o -pl acceptance verify \
     -Dit.test=AcceptanceIT -Dfailsafe.failIfNoSpecifiedTests=false \
     -Dporelo.acceptance.host="$PORELO_ACCEPTANCE_HOST" \
     -Dporelo.acceptance.user="$PORELO_ACCEPTANCE_USER" \
     -Dcucumber.filter.tags=@github \
     -Dcucumber.features=classpath:org/fuin/porelo/adapters/acceptance/gate/pr-review-github.feature
   ```

   `PORELO_ACCEPTANCE_HOST` is the machine with Porelo and the installed adapter, and `PORELO_ACCEPTANCE_USER` the
   account there that the suite connects as over SSH. The private key is named with
   `-Dporelo.acceptance.key=<file>`, or held in `PORELO_ACCEPTANCE_KEY` in the environment, as
   `porelo-acceptance-kit`'s README says, together with `-Dporelo.acceptance.as` for driving another account's Porelo.
   The unit tests run first, without the cucumber engine; only failsafe runs the scenario.

The module's default selection excludes `@github`.

## Forgejo conversation testing

`pr-review-forgejo.feature` exercises the same conversation through the installed `forgejo` adapter.
On the test machine, as the test account, run
`bash acceptance/src/test/resources/org/fuin/porelo/adapters/acceptance/forgejo/forgejo-pod.sh <new-directory>`;
it loads `/opt/images/forgejo-17.0.0.tar` when needed and serves Forgejo on `https://127.0.0.1:3443/` with SQLite
and an install lock. When Maven runs on another host, such as a build box beside the test VM, pass
`--address <the test machine's IPv4 address>` before the directory: Forgejo then listens there and its certificate
names that address, so Porelo on the test machine and the suite on the other host use one URL; copy `ca.pem` to
the other host and name its path there.

Run Maven and set `PORELO_FORGEJO_URL` from the directory's `url` file,
`PORELO_FORGEJO_TEST_TOKEN` from `token`, `PORELO_FORGEJO_TEST_OWNER` from `owner`, and `PORELO_FORGEJO_CA` to
the path of its `ca.pem`. Read each without its line end, for example
`IFS= read -r PORELO_FORGEJO_TEST_TOKEN < <directory>/token`: a value with whitespace around it fails its first step.

The files have
mode 0600; the script prints paths, never the token or a private key. The suite trusts only that CA and checks
the server's IP SAN; git uses the same CA.

The token has `write:repository`, `write:issue` and `write:user`
scopes (Forgejo 17 asks `write:user` to create the scratch repository), reaches the Porelo-Vault through standard
input as a credential for the git instance at the URL, and owns the scratch
repository. Select `@forgejo` and `gate/pr-review-forgejo.feature` in the command above, with
`-Dcucumber.features=classpath:org/fuin/porelo/adapters/acceptance/gate/pr-review-forgejo.feature`; all four missing or
blank variables fail instead of skipping. The module's default selection excludes `@forgejo`; a custom tag
expression must exclude it unless running this feature.

The step
`the forge adapter "forgejo" trusts the test instance's certificate` appends the CA through SSH to the suite
account's `porelo/ca-certificates.pem` under `$XDG_CONFIG_HOME`, its default when that is unset or not absolute.
It creates a missing file with mode 0600, preserves existing authorities, and removes exactly its addition at
the end of the scenario; a file it created is removed when no other authorities were added. Remove the container and
its directory with `forgejo-pod.sh --remove <directory>`.

The suite's `/api/v1` calls, each seen answering on
Forgejo 17.0.0, are `GET /user`, `POST /user/repos`, `GET /repos/{owner}/{repo}/branches/{branch}` (Forgejo lists a
pushed branch a moment after the push, and a pull request opened before answers 404),
`POST /repos/{owner}/{repo}/pulls`, `GET /repos/{owner}/{repo}/pulls/{index}/reviews` (paged),
`GET /repos/{owner}/{repo}/pulls/{index}/reviews/{id}/comments` (one answer: Forgejo ignores page and limit there),
`POST /repos/{owner}/{repo}/pulls/{index}/reviews` and `DELETE /repos/{owner}/{repo}`; the script's readiness check
is `GET /version`. The recorded-response tests pin their request and response shapes.
