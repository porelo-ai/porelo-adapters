"""Signs in at Forgejo 17 in podman as Porelo does, and records GET /user for the contract suite's account cases.

It starts Forgejo in a pod of its own, makes an account and registers a public OAuth2 client with a loopback
redirect, then runs the browser grant with PKCE without a browser: it signs in to the web page, grants the client
the scopes the adapter's sign-in asks, and turns the code into a token at the token URL. With that token it records
GET /api/v1/user, checks that the token reaches what the adapter does (a pull request opened, a review comment
written, the build's runs read) and that the scopes bound it, renews it with its refresh token, and after the
client is deleted records the refused GET /api/v1/user. Everything it makes is named porelo-forgejo-sign-in* and
removed on exit; no token or password reaches a command line, a file outside a private folder, or the output.

Usage: python3 -I record-forgejo-sign-in.py <out-dir>
  <out-dir>  receives account/01.json and account-refused/01.json, and checks.txt with what was checked
"""

import base64
import datetime
import hashlib
import html.parser
import http.cookiejar
import json
import pathlib
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

POD = "porelo-forgejo-sign-in"
PORT = 3997
BASE = "http://127.0.0.1:%d/" % PORT
API = BASE + "api/v1"
FORGEJO = "codeberg.org/forgejo/forgejo:17.0.0"
SCOPES = "write:repository read:user"
REDIRECT = "http://127.0.0.1/callback"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class Forms(html.parser.HTMLParser):
    """The hidden and named inputs of every form of a page, by the form's action."""

    def __init__(self):
        super().__init__()
        self.forms, self.action = {}, None

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "form":
            self.action = attrs.get("action", "")
            self.forms.setdefault(self.action, {})
        elif tag == "input" and self.action is not None and attrs.get("name"):
            self.forms[self.action][attrs["name"]] = attrs.get("value") or ""

    def handle_endtag(self, tag):
        if tag == "form":
            self.action = None


def podman(*args, check=True):
    return subprocess.run(["podman", *args], check=check, capture_output=True, text=True)


def send(opener, method, url, data=None, headers=None, form=False):
    body = None
    headers = dict(headers or {})
    if data is not None:
        if form:
            body = urllib.parse.urlencode(data).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            body = json.dumps(data).encode()
            headers["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with opener.open(request, timeout=30) as answer:
            return answer.status, dict(answer.headers), answer.read().decode()
    except urllib.error.HTTPError as refused:
        return refused.code, dict(refused.headers), refused.read().decode()


def bearer(token):
    return {"Authorization": "Bearer " + token}


def exchange(capture, status, headers, body, day):
    content_type = next((v for k, v in headers.items() if k.lower() == "content-type"), "")
    return {
        "recorded": True,
        "source": "Forgejo 17.0.0 in podman, " + day,
        "capture": capture,
        "method": "GET",
        "path": "/api/v1/user",
        "status": status,
        "headers": {"content-type": content_type},
        "body": body,
    }


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    out = pathlib.Path(sys.argv[1])
    if podman("pod", "exists", POD, check=False).returncode == 0:
        sys.exit("REFUSED: pod %s exists" % POD)
    secrets_seen = []
    checks = []

    def check(what, ok):
        checks.append(("ok   " if ok else "FAIL ") + what)
        print(checks[-1])
        return ok

    try:
        podman("pod", "create", "--name", POD, "-p", "127.0.0.1:%d:3000" % PORT)
        podman("run", "-d", "-q", "--pod", POD, "--name", POD + "-forgejo",
               "-e", "FORGEJO__security__INSTALL_LOCK=true", "-e", "FORGEJO__database__DB_TYPE=sqlite3",
               "-e", "FORGEJO__server__ROOT_URL=" + BASE, FORGEJO)
        plain = urllib.request.build_opener(NoRedirect)
        for _ in range(60):
            try:
                if send(plain, "GET", API + "/version")[0] == 200:
                    break
            except (urllib.error.URLError, ConnectionError):
                pass
            time.sleep(2)
        password = secrets.token_urlsafe(18)
        secrets_seen.append(password)
        # The password reaches forgejo through its standard input, never its command line.
        subprocess.run(
            ["podman", "exec", "-i", "-u", "git", POD + "-forgejo", "sh", "-c",
             'read -r p; forgejo admin user create --admin --username core --password "$p" '
             "--email core@example.invalid --must-change-password=false"],
            input=password + "\n", check=True, capture_output=True, text=True)
        basic = {"Authorization": "Basic " + base64.b64encode(("core:" + password).encode()).decode()}

        status, _, body = send(plain, "POST", API + "/user/applications/oauth2",
                               {"name": "porelo", "redirect_uris": [REDIRECT], "confidential_client": False}, basic)
        if status != 201:
            sys.exit("REFUSED: registering the client answered %d" % status)
        client = json.loads(body)
        client_id, app_id = client["client_id"], client["id"]
        check("a public client is registered without a secret kept",
              client.get("confidential_client") is False)

        # The person's browser: a session at the instance, then the grant page.
        jar = http.cookiejar.CookieJar()
        browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), NoRedirect)
        _, _, page = send(browser, "GET", BASE + "user/login")
        forms = Forms()
        forms.feed(page)
        login = next((f for a, f in forms.forms.items() if "user_name" in f), None)
        if login is None:
            sys.exit("REFUSED: the sign-in page shows no sign-in form: %s"
                     % {a: sorted(f) for a, f in forms.forms.items()})
        login.update({"user_name": "core", "password": password})
        status, _, _ = send(browser, "POST", BASE + "user/login", login, form=True)
        check("the person signs in to the web page", status in (302, 303))

        verifier = secrets.token_urlsafe(48)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        state = secrets.token_urlsafe(12)
        # A loopback redirect on a port of the moment, as RFC 8252 lets a native client choose it.
        redirect = "http://127.0.0.1:%d/callback" % (40000 + secrets.randbelow(20000))
        query = urllib.parse.urlencode({
            "client_id": client_id, "redirect_uri": redirect, "response_type": "code", "state": state,
            "scope": SCOPES, "code_challenge": challenge, "code_challenge_method": "S256"})
        status, headers, page = send(browser, "GET", BASE + "login/oauth/authorize?" + query)
        if status == 200:
            forms = Forms()
            forms.feed(page)
            grant = next((f for a, f in forms.forms.items() if a.endswith("/login/oauth/grant")), None)
            if grant is None:
                sys.exit("REFUSED: the authorization page shows no grant form")
            grant["granted"] = "true"
            status, headers, _ = send(browser, "POST", BASE + "login/oauth/grant", grant, form=True)
        location = headers.get("Location") or headers.get("location") or ""
        check("a loopback redirect on any port is accepted", location.startswith(redirect))
        answered = urllib.parse.parse_qs(urllib.parse.urlsplit(location).query)
        check("the state comes back unchanged", answered.get("state") == [state])
        code = answered["code"][0]

        token_url = BASE + "login/oauth/access_token"
        status, _, body = send(plain, "POST", token_url, {
            "grant_type": "authorization_code", "client_id": client_id, "code": code,
            "redirect_uri": redirect, "code_verifier": verifier}, form=True)
        if status != 200:
            sys.exit("REFUSED: the token URL answered %d" % status)
        tokens = json.loads(body)
        access, refresh = tokens["access_token"], tokens["refresh_token"]
        secrets_seen += [access, refresh]
        check("the grant gives an access token for %s s with a refresh token" % tokens.get("expires_in"),
              bool(access) and bool(refresh) and int(tokens.get("expires_in", 0)) > 0)
        status, _, _ = send(plain, "POST", token_url, {
            "grant_type": "authorization_code", "client_id": client_id, "code": code,
            "redirect_uri": redirect, "code_verifier": "wrong" + verifier}, form=True)
        check("a code is not turned into a token twice or without its verifier", status in (400, 401))

        day = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
        status, headers, body = send(plain, "GET", API + "/user", headers=bearer(access))
        user = json.loads(body)
        check("the token names its account", status == 200 and user.get("login") == "core")
        account = exchange("user", status, headers, body, day)

        # What the adapter does with it: a repository's pull request opened, a review comment, the build's runs.
        send(plain, "POST", API + "/user/repos", {"name": "probe", "auto_init": True, "default_branch": "main"}, basic)
        fixed = base64.b64encode(b"fixed\n").decode()
        send(plain, "POST", API + "/repos/core/probe/contents/fix.txt",
             {"content": fixed, "message": "Fix the login", "branch": "main", "new_branch": "porelo/t"}, basic)
        status, _, body = send(plain, "POST", API + "/repos/core/probe/pulls",
                               {"base": "main", "head": "porelo/t", "title": "Fix the login"}, bearer(access))
        check("the token opens a pull request", status == 201)
        number = json.loads(body).get("number")
        status, _, _ = send(plain, "POST", API + "/repos/core/probe/pulls/%s/reviews" % number,
                            {"event": "COMMENT", "body": "", "comments": [
                                {"path": "fix.txt", "new_position": 1, "body": "Check this line."}]},
                            bearer(access))
        check("the token writes a review comment", status == 200)
        status, _, _ = send(plain, "GET", API + "/repos/core/probe/actions/runs?page=1&limit=50", headers=bearer(access))
        check("the token reads the build's runs", status == 200)
        status, _, _ = send(plain, "POST", API + "/repos/core/probe/issues", {"title": "Out of scope"}, bearer(access))
        check("the scopes bound the token: writing an issue is refused", status == 403)
        status, _, _ = send(plain, "GET", API + "/user/orgs", headers=bearer(access))
        check("the scopes bound the token: reading organizations is refused", status == 403)

        status, _, body = send(plain, "POST", token_url, {
            "grant_type": "refresh_token", "client_id": client_id, "refresh_token": refresh}, form=True)
        renewed = json.loads(body).get("access_token", "") if status == 200 else ""
        secrets_seen += [renewed, json.loads(body).get("refresh_token", "")] if status == 200 else []
        status, _, _ = send(plain, "GET", API + "/user", headers=bearer(renewed or "none"))
        check("the token renewed at the token URL without a secret works", bool(renewed) and status == 200)

        status, _, _ = send(plain, "DELETE", API + "/user/applications/oauth2/%d" % app_id, headers=basic)
        check("the client is deleted", status == 204)
        status, headers, body = send(plain, "GET", API + "/user", headers=bearer(renewed or access))
        check("a token of a deleted client is refused", status == 401)
        # Forgejo names the refused token in its message; the suite lends its own in its place.
        refused = exchange("user-revoked-token", status, headers, body.replace(renewed or access, "{{token}}"), day)

        for name, record in (("account", account), ("account-refused", refused)):
            folder = out / name
            folder.mkdir(parents=True, exist_ok=True)
            (folder / "01.json").write_text(json.dumps(record, indent=2) + "\n")
        (out / "checks.txt").write_text("\n".join(checks) + "\n")
        leaked = [str(p) for p in out.rglob("*") if p.is_file() and any(s and s in p.read_text() for s in secrets_seen)]
        if leaked:
            for path in leaked:
                pathlib.Path(path).unlink()
            sys.exit("REFUSED: a token or password was in a recording, which is removed: %s" % leaked)
        if any(line.startswith("FAIL") for line in checks):
            sys.exit("a check failed; see checks.txt")
    finally:
        podman("pod", "rm", "-f", POD, check=False)
        print("removed pod", POD)


if __name__ == "__main__":
    main()
