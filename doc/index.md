# Build adapters

A build adapter tells a task in an `online` project how the build of its push went on GitHub or Forgejo.

- **The build, seen from the task.** The forge's Actions build the pushed branch where the task cannot see; Porelo
  asks the adapter about each commit the task pushes and hands the answer to the task.
- **Why a build failed.** When the build of a pushed `main` fails, the task learns the failing job, such as
  `Build / test`, and reads the last 64 KiB of its log, so it can push a fix.
- **A build still running.** The answer is `running`, with every workflow run of the commit and its state so far.
- **Outside the task.** The adapter runs on the host, never inside a task, and the token it reads the forge with
  never enters one.

## Installing it

From the same package repositories as Porelo, on any system Porelo supports (Ubuntu 26.04, Debian 13, Fedora 43
and 44) and on both its architectures, x86-64 and arm64, one package per forge:

```
sudo apt install porelo-adapter-github       # Debian and Ubuntu, GitHub
sudo apt install porelo-adapter-forgejo      # Debian and Ubuntu, Forgejo
sudo dnf install porelo-adapter-github       # Fedora, GitHub
sudo dnf install porelo-adapter-forgejo      # Fedora, Forgejo
```

Each package depends on `porelo-client`, the small package that asks the adapters, and not on `porelo`. It puts its
adapter at `/usr/libexec/porelo/adapters/<name>/adapter`, where Porelo looks for the adapter of that name, the name
its describe answers; nothing is registered or copied into an account. Whether it is there and answers, by what it
describes: its name, its services with the contract version and the functions it serves of each, the credential kind
each takes, and the addresses its forge hosts git at:

```
/usr/libexec/porelo/adapters/github/adapter describe
/usr/libexec/porelo/adapters/forgejo/adapter describe
```

### On macOS and Windows

For Porelo's window there, both adapters come in one archive for macOS on Apple silicon (`macos-arm64.tar.gz`) and one
for Windows on x86-64 (`windows-x64.zip`), under `porelo-files/porelo-adapters/<version>/` of Porelo's Artifactory with a
`SHA256SUMS`. Each holds `adapters/<name>/adapter`, `adapter.exe` on Windows, and the third-party notices. The pointer
`porelo-files/porelo-adapters/<channel>/<system>/latest.json` names the newest `version` with its `file`, `sha256` and
`commit`, where the channel is `snapshots` or `releases` and the system `macos-arm64` or `windows-x64`. All of it is read
without a login.

What is tested there is a person's keys, profile and membership, what a token reaches, and whose account a token is. The
programs are the same as on Linux, but **builds, reviews, pull requests, boards and the administration of a repository are
neither tested nor promised on these systems**.

### What an adapter describes

The Forgejo adapter answers on one line, shown here wrapped and without the facts about its forge that follow:

```json
{
  "adapter": "forgejo",
  "services": [
    {"name": "review", "contract": "Review", "version": "3.1",
     "functions": ["read", "open", "thread-open", "account", "sign-in", "list", "close", "fork"],
     "credentialKinds": ["token"]},
    {"name": "build", "contract": "Build", "version": "4.0",
     "functions": ["read-status", "read-log"], "credentialKinds": ["token"]},
    {"name": "directory", "contract": "Directory", "version": "2.1",
     "functions": ["profile", "keys", "membership", "reach", "reachable", "repositories", "revision"],
     "credentialKinds": ["token"]},
    {"name": "admin", "contract": "Admin", "version": "2.0",
     "functions": ["deploy-keys", "repository-create"], "credentialKinds": ["token"]}
  ],
  "git": {"addresses": ["https://<host>/", "http://127.0.0.1:<port>/", "http://[::1]:<port>/",
                        "http://localhost:<port>/"]}
}
```

| Adapter | Review functions | Build functions | Git addresses |
|---|---|---|---|
| `github` | `read`, `open`, `comment`, `thread-open`, `thread-resolve`, `account`, `sign-in`, `list`, `close`, `fork` | `read-status`, `read-log` | `https://<host>/`, `ssh://git@<host>/`, `https://github.com/`, `ssh://git@github.com/` |
| `forgejo` | `read`, `open`, `thread-open`, `account`, `sign-in`, `list`, `close`, `fork` | `read-status`, `read-log` | `https://<host>/`, `http://127.0.0.1:<port>/`, `http://[::1]:<port>/`, `http://localhost:<port>/` |

| Adapter | Directory functions | Administration functions |
|---|---|---|
| `github` | `profile`, `keys`, `membership`, `reach`, `reachable`, `installation`, `revision`, `host-keys` | `deploy-keys`, `repository-create` |
| `forgejo` | `profile`, `keys`, `membership`, `reach`, `reachable`, `repositories`, `revision` | `deploy-keys`, `repository-create` |

The `github` adapter also serves the issues service (contract `Issues 3.0`) with `read`, `unlisted`, `comments`,
`labels`, `execute` and `attachments`; the `forgejo` adapter serves none.

`<host>` stands for the forge instance's own host and `<port>` for its own port: the `forgejo` adapter also covers
a host's own Forgejo over http on the loopback interface, at any port, and no other host over http. Neither adapter
approves or merges a pull request; a function an adapter leaves out is answered `NotSupported` before its forge is
asked anything.

The `github` adapter also names `github.com`, so Porelo gives an address there to it alone; the `forgejo` adapter
covers any host.

An adapter at `porelo/adapters/<name>/adapter` under the account's own data directory is found first, for one account only;
the packages need none.

A project's file names the forge and the name of the token in Porelo's vault; a Forgejo project also names its API:

```yaml
builds:
  forge: github
  credential: github
```

```yaml
builds:
  forge: forgejo
  api: https://<host>/api/v1
  credential: forgejo
```

A GitHub token is fine-grained, with **Actions: Read** and **Contents: Read** on the repositories the tasks push to,
and **Pull requests: Read and write** for reviews and to open the task's pull request. A Forgejo token for builds needs **read:repository**; the
review token needs **read:repository**, **read:user**, and **write:repository** to open the task's pull request or
write a review comment, and **write:issue** to close a pull request with a comment.
[How the adapters answer](adapters.md) says why each is needed.

## How it works

- **Porelo starts the adapter, reads its describe over `Adapter 2.1` and speaks
  `Build 4.0`, `Review 3.1`, `Directory 2.1`, `Admin 2.0` and `Issues 3.0` with it**, contracts of `porelo-contracts`,
  each as far as its describe names it, over HTTP on an owner-only Unix socket, through
  `porelo-build-api`.
- **It answers the head commit of a branch and what the build of a commit did**: the verdict across its workflow
  runs, the failing job, and the last 64 KiB of that job's log. Beside the build, it serves one person's review of a
  pull request in Porelo's review profile 2, lists, closes and forks pull requests, reads a forge's accounts, keys
  and repositories, and writes a repository's deploy keys and a new repository.
- **It holds no secret**: Porelo reads the forge token from its vault and passes it in each call, and the token never
  follows a redirect.

[How the adapters answer](adapters.md) describes each forge in detail, and the
[contract documentation](contract.md) the cases every adapter is held to.
[Testing against a real forge](acceptance.md) says how the two live pull request scenarios run.
