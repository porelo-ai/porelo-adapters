"""Turns the captures of record-github-pulls.sh into the exchange files of the three GitHub pull request cases.

Usage: python3 -I convert-github-pulls.py <capture-dir> <review-cases-dir>

<review-cases-dir> holds the case directories pull-request-open-github, pull-request-opened-github and
pull-request-refused-github, each with its case.json. The exchange files are written beside it, and the pull request's
number in each case.json is set to the recorded one. Nothing is sent anywhere. The API and web addresses in the bodies
become the templates {{api}} and {{web}}, the paths gain /api/v3 where the recording used api.github.com, and the run
is refused when a token of the environment is in anything it writes.
"""

import json
import os
import pathlib
import re
import sys
from urllib.parse import urlsplit

CASES = {
    "pull-request-open-github": [("repo", "01"), ("pulls-one", "02")],
    "pull-request-opened-github": [("repo", "01"), ("pulls-none", "02"), ("branch", "03"), ("open", "04")],
    "pull-request-refused-github": [("repo", "01"), ("pulls-none", "02"), ("branch", "03"), ("open-read-only", "04")],
}


def fail(text):
    print("REFUSED: " + text, file=sys.stderr)
    sys.exit(1)


def meta(captures):
    values = {}
    for line in (captures / "meta.txt").read_text().splitlines():
        key, _, value = line.partition("=")
        values[key] = value
    return values


def index(captures):
    found = {}
    for position, line in enumerate((captures / "index.txt").read_text().splitlines(), start=1):
        name, status, method, url = line.split(" ", 3)
        found[name] = (position, int(status), method, url)
    return found


def last_headers(path):
    """The headers of the last response in a curl dump, as a name to value map in lower case."""
    blocks = [b for b in path.read_text().replace("\r\n", "\n").split("\n\n") if b.strip()]
    headers = {}
    for line in blocks[-1].split("\n")[1:]:
        name, _, value = line.partition(":")
        headers[name.strip().lower()] = value.strip()
    return headers


ACCOUNT = {}


def scrub(node):
    """Gives the recording account's own objects an invented id, node id and avatar, and its id in any URL."""
    if isinstance(node, dict):
        if node.get("login") == ACCOUNT["login"] or node.get("id") == ACCOUNT["id"] and "login" in node:
            for key, invented in (("id", 3), ("node_id", "FIXTURE_NODE_3"), ("gravatar_id", "")):
                if key in node:
                    node[key] = invented
        for key, value in node.items():
            node[key] = scrub(value)
    elif isinstance(node, list):
        return [scrub(value) for value in node]
    elif isinstance(node, str):
        return node.replace("/u/%d" % ACCOUNT["id"], "/u/3")
    return node


def scrubbed(text):
    try:
        parsed = json.loads(text)
    except ValueError:
        return text
    return json.dumps(scrub(parsed), separators=(",", ":"), ensure_ascii=False)


def templated(text, api, web):
    return text.replace(api, "{{api}}").replace(web, "{{web}}")


def exchange(captures, entry, api, web, recorded, name):
    position, status, method, url = entry
    stem = captures / ("%02d-%s" % (position, name))
    parts = urlsplit(url)
    path = parts.path + ("?" + parts.query if parts.query else "")
    if parts.netloc == "api.github.com":
        path = "/api/v3" + path
    original = last_headers(stem.with_suffix(".headers"))
    headers = {}
    if "content-type" in original:
        headers["content-type"] = original["content-type"]
    if "link" in original:
        headers["link"] = templated(original["link"], api, web)
    result = {
        "recorded": True,
        "source": "%s, %s" % (parts.netloc.replace("api.github.com", "github.com"), recorded),
        "capture": name,
        "method": method,
        "path": path,
    }
    request = stem.with_suffix(".request")
    if request.exists():
        result["requestBody"] = json.loads(request.read_text())
    result["status"] = status
    result["headers"] = headers
    result["body"] = templated(scrubbed(stem.with_suffix(".body").read_text()), api, web)
    return result


def main():
    if len(sys.argv) != 3:
        fail("usage: convert-github-pulls.py <capture-dir> <review-cases-dir>")
    captures = pathlib.Path(sys.argv[1])
    cases = pathlib.Path(sys.argv[2])
    info = meta(captures)
    api = info["api"]
    web = "https://github.com" if api == "https://api.github.com" else api[: -len("/api/v3")]
    recorded = info["recorded"]
    entries = index(captures)
    expected = {"repo": 200, "pulls-none": 200, "branch": 200, "open-read-only": 403, "open": 201, "pulls-one": 200}
    for name, status in expected.items():
        if name not in entries or entries[name][1] != status:
            fail("%s is missing or did not answer %d" % (name, status))
    opened = json.loads((captures / ("%02d-open.body" % entries["open"][0])).read_text())["number"]
    listed = json.loads((captures / ("%02d-pulls-one.body" % entries["pulls-one"][0])).read_text())
    if len(listed) != 1 or listed[0]["number"] != opened:
        fail("the list after opening does not hold exactly the pull request opened")
    tokens = [os.environ[k].encode() for k in ("GITHUB_TOKEN", "GITHUB_READ_TOKEN") if os.environ.get(k)]
    # The recording account's login and its commits' address are a real person's: the fixtures name an invented one.
    account = json.loads((captures / ("%02d-open.body" % entries["open"][0])).read_text())["user"]["login"]
    branch = json.loads((captures / ("%02d-branch.body" % entries["branch"][0])).read_text())
    owner = json.loads((captures / ("%02d-open.body" % entries["open"][0])).read_text())["user"]
    ACCOUNT.update(login=account, id=owner["id"])
    people = {account: "fixture-reviewer", owner["node_id"]: "FIXTURE_NODE_3"}
    for role in ("author", "committer"):
        # A display name that is the login itself keeps the login's invented value.
        people.setdefault(branch["commit"]["commit"][role]["name"], "Fixture Reviewer")
    for role in ("author", "committer"):
        people[branch["commit"]["commit"][role]["email"]] = "fixture-reviewer@example.invalid"
    written = {}
    for case, steps in CASES.items():
        directory = cases / case
        definition = json.loads((directory / "case.json").read_text())
        owner_repo = info["repository"]
        if not definition["parameters"]["upstream"].endswith("/" + owner_repo):
            fail("%s names another repository than %s" % (case, owner_repo))
        for name, file in steps:
            text = json.dumps(exchange(captures, entries[name], api, web, recorded, name), indent=2, ensure_ascii=False)
            for real, invented in people.items():
                text = text.replace(real, invented)
            written[directory / (file + ".json")] = text + "\n"
        answer = definition["expected"].get("answer")
        if answer is not None:
            answer["url"] = re.sub(r"/pull/[0-9]+$", "/pull/%d" % opened, answer["url"])
        written[directory / "case.json"] = json.dumps(definition, indent=2, ensure_ascii=False) + "\n"
    for path, text in written.items():
        if any(token in text.encode() for token in tokens):
            fail("a token is in " + str(path))
        if re.search(r'"id\\?":\s*%d\b|/u/%d\b' % (ACCOUNT["id"], ACCOUNT["id"]), text):
            fail("the recording account's id is still in " + str(path))
        if any(real in text for real in people):
            fail("the recording account is still named in " + str(path))
    for path, text in written.items():
        path.write_text(text)
        print("wrote", path)


main()
