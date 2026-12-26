#!/usr/bin/env python3
"""Holds what both adapters describe to what this repository says they serve.

usage: check-describe.py <github executable> <forgejo executable>
"""
import json
import os
import subprocess
import sys

expected = {
    "github": {
        "review": ("Review", "3.1", {"read", "open", "comment", "thread-open", "thread-resolve", "account", "sign-in", "list", "close", "fork"}),
        "build": ("Build", "4.0", {"read-status", "read-log"}),
        "directory": ("Directory", "2.1", {"profile", "keys", "membership", "reach", "reachable", "installation", "revision", "host-keys"}),
        "admin": ("Admin", "2.0", {"deploy-keys", "repository-create"}),
        "issues": ("Issues", "3.0", {"read", "labels", "unlisted", "comments", "execute", "attachments"}),
        "git": {"https://<host>/", "ssh://git@<host>/", "https://github.com/", "ssh://git@github.com/"},
        "keySettingsPage": "settings/keys",
        "displayName": "GitHub",
        "ciPaths": [".github/workflows/", ".github/actions/"],
        "apiAliases": [{"web": "github.com", "api": "api.github.com"}],
        "knownHosts": [{"label": "GitHub", "host": "githubusercontent.com"}],
        "revocationPrefixes": {"Iv", "Ov"},
    },
    "forgejo": {
        "review": ("Review", "3.1", {"read", "open", "thread-open", "account", "sign-in", "list", "close", "fork"}),
        "build": ("Build", "4.0", {"read-status", "read-log"}),
        "directory": ("Directory", "2.1", {"profile", "keys", "membership", "reach", "reachable", "repositories", "revision"}),
        "admin": ("Admin", "2.0", {"deploy-keys", "repository-create"}),
        "git": {"https://<host>/", "http://127.0.0.1:<port>/", "http://[::1]:<port>/", "http://localhost:<port>/"},
        "keySettingsPage": "user/settings/keys",
        "displayName": "Forgejo",
        "ciPaths": [".forgejo/workflows/", ".gitea/workflows/", ".github/workflows/", ".github/actions/"],
        "apiAliases": [],
        "knownHosts": [{"label": "Codeberg", "host": "codeberg.org"}],
        "revocationPrefixes": set(),
    },
}
if len(sys.argv) != 3:
    sys.exit(__doc__)
for (forge, wanted), executable in zip(expected.items(), sys.argv[1:]):
    # The describe needs nothing of its caller, so it gets nothing. On Windows it gets what Porelo passes there: the system's
    # folder, without which no program starts, and the place of the person's settings, which no program may guess.
    passed = ("SYSTEMROOT", "APPDATA")
    environment = {name: os.environ[name] for name in passed} if os.name == "nt" else {"PATH": "/usr/bin:/bin"}
    answer = subprocess.run(
        [executable, "describe"], env=environment, stdout=subprocess.PIPE, check=True, timeout=60
    ).stdout
    print(answer.decode())
    said = json.loads(answer)
    assert said["adapter"] == forge, (forge, said["adapter"])
    services = {s["name"]: s for s in said["services"]}
    facts = {"git", "keySettingsPage", "displayName", "ciPaths", "apiAliases", "knownHosts", "revocationPrefixes"}
    names = set(wanted) - facts
    assert set(services) == names, (forge, set(services))
    for name in sorted(names):
        contract, version, functions = wanted[name]
        service = services[name]
        got = (service["contract"], service["version"], set(service["functions"]))
        assert got == (contract, version, functions), (forge, name, got)
        assert service["credentialKinds"] == ["token"], (forge, name, service["credentialKinds"])
    assert set(said["git"]["addresses"]) == wanted["git"], (forge, said["git"])
    assert said["keySettingsPage"] == wanted["keySettingsPage"], (forge, said.get("keySettingsPage"))
    assert said["displayName"] == wanted["displayName"], (forge, said.get("displayName"))
    alike = {
        "accountKeysPage": "<login>.keys",
        "deployKeysPage": "<owner>/<repository>/settings/keys",
        "pullRequestRef": "refs/pull/<number>/head",
        "gitUserName": "x-access-token",
    }
    for name, value in alike.items():
        assert said.get(name) == value, (forge, name, said.get(name))
    # What only the forge knows, which Porelo shows and uses without knowing the forge.
    assert said["ciPaths"] == wanted["ciPaths"], (forge, said.get("ciPaths"))
    assert said.get("apiAliases", []) == wanted["apiAliases"], (forge, said.get("apiAliases"))
    assert said["knownHosts"] == wanted["knownHosts"], (forge, said.get("knownHosts"))
    hints = said["revocationHints"]
    assert set(hints.get("byClientPrefix", {})) == wanted["revocationPrefixes"], (forge, hints)
    assert hints["default"], (forge, hints)
print("both adapters describe what they serve")
