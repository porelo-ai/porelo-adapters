"""Signs in at github.com with Porelo's GitHub App as Porelo does, and records GET /user for the account case.

It starts the device grant the GitHub adapter's sign-in describes, prints the code a person enters at the address
it names, and waits for that person's approval. With the user token it then records GET /user as the contract
suite's account exchange, with an invented account in place of the real one, and checks that the token reaches what
the adapter does in the repository named: the repository, its open pull requests and its build's runs. A token
that expires is renewed once with its refresh token and the client id alone. The token is
held in memory only: it reaches no command line, file or output. GitHub keeps it until it is revoked, so the person
revokes the App's authorization afterwards in their account's settings.

Usage: python3 -I record-github-sign-in.py <client-id> <owner/repo> <out-dir>
  <client-id>   the GitHub App's public client id
  <owner/repo>  a repository the App is installed on and the person may read
  <out-dir>     receives account/01.json and checks.txt
"""

import datetime
import json
import pathlib
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

WEB = "https://github.com/"
API = "https://api.github.com"
VERSION = "2022-11-28"
LOGIN, ID, NODE = "fixture-reviewer", 3, "FIXTURE_NODE_3"


def post(url, fields):
    request = urllib.request.Request(
        url, data=urllib.parse.urlencode(fields).encode(), method="POST",
        headers={"Accept": "application/json", "Content-Type": "application/x-www-form-urlencoded"})
    with urllib.request.urlopen(request, timeout=30) as answer:
        return json.loads(answer.read().decode())


def get(path, token):
    request = urllib.request.Request(API + path, headers={
        "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": VERSION,
        "Authorization": "Bearer " + token})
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
    user["created_at"] = user["updated_at"] = "2026-01-01T00:00:00Z"
    user["id"], user["node_id"] = ID, NODE
    user["avatar_url"] = "https://avatars.githubusercontent.com/u/%d?v=4" % ID
    for key in personal:
        if key in user:
            user[key] = "" if key == "blog" else None
    user["name"] = "Fixture Reviewer"
    text = json.dumps(user, separators=(",", ":")).replace(real[0], LOGIN)
    if any(value in text for value in real):
        sys.exit("REFUSED: a real account value is left in the recording")
    return text


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    client_id, repo, out = sys.argv[1], sys.argv[2], pathlib.Path(sys.argv[3])
    if not re.fullmatch(r"[A-Za-z0-9._-]+/[A-Za-z0-9._-]+", repo) or not re.fullmatch(r"[A-Za-z0-9._-]+", client_id):
        sys.exit("REFUSED: a client id and <owner>/<repo>")
    checks = []

    def check(what, ok):
        checks.append(("ok   " if ok else "FAIL ") + what)
        print(checks[-1], flush=True)

    device = post(WEB + "login/device/code", {"client_id": client_id})
    print("enter the code %s at %s within %d minutes" % (
        device["user_code"], device["verification_uri"], int(device["expires_in"]) // 60), flush=True)
    interval = int(device.get("interval", 5))
    deadline = time.monotonic() + int(device["expires_in"])
    token = None
    while time.monotonic() < deadline:
        time.sleep(interval)
        answer = post(WEB + "login/oauth/access_token", {
            "client_id": client_id, "device_code": device["device_code"],
            "grant_type": "urn:ietf:params:oauth:grant-type:device_code"})
        if "access_token" in answer:
            token, refresh = answer["access_token"], answer.get("refresh_token")
            check("the device grant gives a user token, %s" % (
                "expiring in %s s with a refresh token" % answer["expires_in"] if "expires_in" in answer
                else "which does not expire"), True)
            break
        error = answer.get("error")
        if error == "slow_down":
            interval += 5
        elif error != "authorization_pending":
            sys.exit("REFUSED: the grant ended: %s" % error)
    if token is None:
        sys.exit("REFUSED: the code was not entered in time")

    day = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
    status, content_type, body = get("/user", token)
    check("the token names its account", status == 200 and bool(json.loads(body).get("login")))
    record = {"recorded": True, "source": "github.com, signed in with Porelo's App, " + day, "capture": "user",
              "method": "GET", "path": "/api/v3/user", "status": status,
              "headers": {"content-type": content_type}, "body": invented(body)}
    status, _, _ = get("/repos/" + repo, token)
    check("the token reads the repository", status == 200)
    status, _, _ = get("/repos/%s/pulls?state=open&page=1&per_page=2" % repo, token)
    check("the token reads its open pull requests", status == 200)
    status, _, _ = get("/repos/%s/actions/runs?per_page=1" % repo, token)
    check("the token reads its build's runs", status == 200)

    if refresh:
        # Porelo renews at the token URL with the client id alone: the App has no client secret.
        try:
            renewed = post(WEB + "login/oauth/access_token", {
                "client_id": client_id, "grant_type": "refresh_token", "refresh_token": refresh})
        except urllib.error.HTTPError as refused:
            renewed = {"error": "HTTP %d" % refused.code}
        fresh = renewed.get("access_token")
        status = get("/user", fresh)[0] if fresh else 0
        check("the token renews at the token URL without a client secret%s" % (
            "" if fresh else ": " + str(renewed.get("error"))), bool(fresh) and status == 200)
        token = fresh or token

    folder = out / "account"
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "01.json").write_text(json.dumps(record, indent=2) + "\n")
    (out / "checks.txt").write_text("\n".join(checks) + "\n")
    leaked = [p for p in out.rglob("*") if p.is_file() and token in p.read_text()]
    for path in leaked:
        path.unlink()
    if leaked:
        sys.exit("REFUSED: the token was in a recording, which is removed")
    print("revoke the App's authorization in the account's settings, Applications, Authorized GitHub Apps", flush=True)
    if any(line.startswith("FAIL") for line in checks):
        sys.exit("a check failed; see checks.txt")


if __name__ == "__main__":
    main()
