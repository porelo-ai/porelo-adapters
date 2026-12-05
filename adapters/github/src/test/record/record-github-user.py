"""Records GitHub's answers to GET /user for the contract suite's account cases.

One answer with the token in GITHUB_TOKEN and one with a token GitHub cannot know, written as the suite's exchanges.
The token's account is a real one: its login, id, node id, avatar, name and addresses are replaced by the fixtures'
invented account, and the recording fails if any real value is left. The token reaches this script through the
environment only and is checked to be in no file written.

Usage: GITHUB_TOKEN=<token> python3 -I record-github-user.py <api> <out-dir>
  <api>      https://api.github.com, or https://<host>/api/v3 of an Enterprise Server
  <out-dir>  receives account/01.json and account-refused/01.json
"""

import datetime
import json
import os
import pathlib
import re
import sys
import urllib.error
import urllib.request

VERSION = "2022-11-28"
LOGIN = "fixture-reviewer"
ID = 3
NODE = "FIXTURE_NODE_3"


def call(api, token):
    request = urllib.request.Request(
        api + "/user",
        headers={
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": VERSION,
            "Authorization": "Bearer " + token,
        },
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as answer:
            return answer.status, answer.headers.get("content-type", ""), answer.read().decode()
    except urllib.error.HTTPError as refused:
        return refused.code, refused.headers.get("content-type", ""), refused.read().decode()


def invented(body):
    """The account's answer with the fixtures' invented account in place of the real one."""
    user = json.loads(body)
    personal = ("name", "email", "notification_email", "blog", "company", "location", "bio", "twitter_username")
    real = [str(user["login"]), str(user["id"]), str(user["node_id"])]
    real += [str(user[key]) for key in personal if user.get(key)]
    real += [str(user[key]) for key in ("created_at", "updated_at") if user.get(key)]
    # When the account was made and changed would point to it too.
    user["created_at"] = user["updated_at"] = "2026-01-01T00:00:00Z"
    user["id"] = ID
    user["node_id"] = NODE
    user["avatar_url"] = "https://avatars.githubusercontent.com/u/%d?v=4" % ID
    for key in personal:
        if key in user:
            user[key] = "" if key == "blog" else None
    user["name"] = "Fixture Reviewer"
    # Every URL of the answer names the account by its login.
    text = json.dumps(user, separators=(",", ":")).replace(real[0], LOGIN)
    if any(value in text for value in real):
        sys.exit("REFUSED: a real account value is left in the recording")
    return text


def exchange(capture, path, status, content_type, body, day):
    return {
        "recorded": True,
        "source": "github.com, " + day,
        "capture": capture,
        "method": "GET",
        "path": path,
        "status": status,
        "headers": {"content-type": content_type},
        "body": body,
    }


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    api, out = sys.argv[1].rstrip("/"), pathlib.Path(sys.argv[2])
    if api != "https://api.github.com" and not re.fullmatch(r"https://[A-Za-z0-9.-]+(:[0-9]+)?/api/v3", api):
        sys.exit("REFUSED: api is https://api.github.com or https://<host>/api/v3")
    token = os.environ.get("GITHUB_TOKEN") or sys.exit("environment variable GITHUB_TOKEN")
    path = "/api/v3/user"
    day = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
    status, content_type, body = call(api, token)
    if status != 200:
        sys.exit("REFUSED: GET /user answered %d, expected 200" % status)
    wrong_status, wrong_type, wrong_body = call(api, "ghp_" + "0" * 36)
    if wrong_status != 401:
        sys.exit("REFUSED: GET /user with a wrong token answered %d, expected 401" % wrong_status)
    for name, record in (
        ("account", exchange("user", path, status, content_type, invented(body), day)),
        ("account-refused", exchange("user-wrong-token", path, wrong_status, wrong_type, wrong_body, day)),
    ):
        folder = out / name
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "01.json").write_text(json.dumps(record, indent=2) + "\n")
    written = [p for p in out.rglob("*.json") if token in p.read_text()]
    if written:
        for path in written:
            path.unlink()
        sys.exit("REFUSED: the token was in a recording, which is removed")
    print("recorded account and account-refused")


if __name__ == "__main__":
    main()
