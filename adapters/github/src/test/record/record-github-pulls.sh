#!/bin/bash
# Records GitHub's pull request answers for the contract suite: the repository, the open pull requests of the branch
# porelo/t before and after one is opened, the branch's newest commit, an opening with a token that may only read, and
# the opening itself. It makes the branch porelo/t with one commit "Fix the login" through the contents API, and on exit
# closes the pull request and deletes the branch, also after a failure. The calls are exactly the ones the adapter
# makes: same paths, query order and body.
# Usage: GITHUB_TOKEN=<writing token> GITHUB_READ_TOKEN=<read-only token> record-github-pulls.sh <api> <owner/repo> <out-dir>
#   <api>        https://api.github.com, or https://<host>/api/v3 of an Enterprise Server
#   <owner/repo> a test repository whose default branch exists and that has no branch porelo/t
#   <out-dir>    receives NN-name.{status,headers,body[,request]}, index.txt and meta.txt
# GITHUB_TOKEN needs Contents and Pull requests: Read and write; GITHUB_READ_TOKEN needs both as Read only. Neither is
# ever put on a command line: curl takes each from a config file in a private directory that is removed on exit.
set -euo pipefail
umask 077
API=${1:?api base}
REPO=${2:?owner/repo}
OUT=${3:?out dir}
: "${GITHUB_TOKEN:?environment variable GITHUB_TOKEN}"
: "${GITHUB_READ_TOKEN:?environment variable GITHUB_READ_TOKEN}"
case "$API" in
https://api.github.com | https://*/api/v3) ;;
*)
    echo "REFUSED: api is https://api.github.com or https://<host>/api/v3" >&2
    exit 2
    ;;
esac
API=${API%/}
if ! [[ "$REPO" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]]; then
    echo "REFUSED: repository is <owner>/<repo>" >&2
    exit 2
fi
OWNER=${REPO%%/*}
BRANCH=porelo/t
VERSION=2026-03-10
if [ -e "$OUT" ] && [ -n "$(ls -A "$OUT" 2>/dev/null)" ]; then
    echo "REFUSED: $OUT is not empty" >&2
    exit 2
fi
mkdir -p "$OUT"
W=$(mktemp -d "${TMPDIR:-/tmp}/record-github-pulls.XXXXXX")
chmod 700 "$W"
PULL=
REF_ATTEMPTED=0
cleanup() {
    local status=$?
    set +e
    if [ -n "$PULL" ]; then
        curl -sS -K "$W/auth.cfg" -H "Accept: application/vnd.github+json" -H "X-GitHub-Api-Version: $VERSION" \
            -H 'Content-Type: application/json' -X PATCH -d '{"state":"closed"}' -o /dev/null \
            -w "closed pull request %{http_code}\n" "$API/repos/$REPO/pulls/$PULL"
    fi
    if [ "$REF_ATTEMPTED" = 1 ]; then
        curl -sS -K "$W/auth.cfg" -H "Accept: application/vnd.github+json" -H "X-GitHub-Api-Version: $VERSION" \
            -X DELETE -o /dev/null -w "deleted branch %{http_code}\n" "$API/repos/$REPO/git/refs/heads/$BRANCH"
    fi
    rm -rf "$W"
    echo "removed $W"
    exit "$status"
}
trap cleanup EXIT
printf 'header = "Authorization: Bearer %s"\n' "$GITHUB_TOKEN" >"$W/auth.cfg"
printf 'header = "Authorization: Bearer %s"\n' "$GITHUB_READ_TOKEN" >"$W/read.cfg"
H=(-H "Accept: application/vnd.github+json" -H "X-GitHub-Api-Version: $VERSION")
a() { curl -fsS -K "$W/auth.cfg" "${H[@]}" "$@"; }
json() { python3 -I -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }

DEFAULT=$(a "$API/repos/$REPO" | json default_branch)
if curl -s -o /dev/null -K "$W/auth.cfg" "${H[@]}" -w '%{http_code}' "$API/repos/$REPO/git/ref/heads/$BRANCH" | grep -qx 200; then
    echo "REFUSED: $REPO already has the branch $BRANCH" >&2
    exit 1
fi
HEAD=$(a "$API/repos/$REPO/git/ref/heads/$DEFAULT" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["object"]["sha"])')
REF_ATTEMPTED=1
a -H 'Content-Type: application/json' -X POST -d "{\"ref\":\"refs/heads/$BRANCH\",\"sha\":\"$HEAD\"}" \
    "$API/repos/$REPO/git/refs" >/dev/null
FILE=fix-$(date -u +%s).txt
CONTENT=$(printf 'fixed\n' | base64 -w0)
a -H 'Content-Type: application/json' -X PUT \
    -d "{\"message\":\"Fix the login\",\"content\":\"$CONTENT\",\"branch\":\"$BRANCH\"}" \
    "$API/repos/$REPO/contents/$FILE" >/dev/null

n=0
rec() { # rec <name> <method> <url> [auth|read] [body]
    n=$((n + 1))
    local f
    f=$(printf '%s/%02d-%s' "$OUT" "$n" "$1")
    local cfg=$W/auth.cfg
    [ "${4:-auth}" = read ] && cfg=$W/read.cfg
    local data=()
    if [ -n "${5:-}" ]; then
        data=(-H 'Content-Type: application/json' -d "$5")
        printf '%s' "$5" >"$f.request"
    fi
    curl -sS -K "$cfg" "${H[@]}" -X "$2" "${data[@]}" -D "$f.headers" -o "$f.body" -w '%{http_code}' "$3" >"$f.status"
    echo "$1 $(cat "$f.status") $2 $3" >>"$OUT/index.txt"
}
OPEN="{\"title\":\"Fix the login\",\"head\":\"$BRANCH\",\"base\":\"$DEFAULT\"}"
LIST="$API/repos/$REPO/pulls?state=open&head=$OWNER%3Aporelo%2Ft&page=1&per_page=2"
rec repo GET "$API/repos/$REPO"
rec pulls-none GET "$LIST"
rec branch GET "$API/repos/$REPO/branches/$BRANCH"
rec open-read-only POST "$API/repos/$REPO/pulls" read "$OPEN"
rec open POST "$API/repos/$REPO/pulls" auth "$OPEN"
for f in "$OUT"/*-open.body "$OUT"/*-open-read-only.body; do
    [ -f "$f" ] || continue
    if [ "$(cat "${f%.body}.status")" = 201 ]; then
        PULL=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["number"])' "$f" 2>/dev/null || true)
    fi
done
rec pulls-one GET "$LIST"
# Each answer must be the one the contract cases expect; a recording of anything else is no recording.
expect() { # expect <name> <status>
    local got
    got=$(grep -h "^$1 " "$OUT/index.txt" | cut -d' ' -f2)
    [ "$got" = "$2" ] || {
        echo "REFUSED: $1 answered $got, expected $2" >&2
        exit 1
    }
}
expect repo 200
expect pulls-none 200
expect branch 200
expect open-read-only 403
expect open 201
expect pulls-one 200
printf 'api=%s\nrepository=%s\nbranch=%s\nrecorded=%s\n' "$API" "$REPO" "$BRANCH" "$(date -u +%F)" >"$OUT/meta.txt"

# No token may be in any capture; the tokens reach this check through the environment only.
python3 -I - "$OUT" <<'PY'
import os, pathlib, sys
tokens = [os.environ[k].encode() for k in ("GITHUB_TOKEN", "GITHUB_READ_TOKEN")]
bad = [p.name for p in pathlib.Path(sys.argv[1]).iterdir() if any(t in p.read_bytes() for t in tokens)]
print("token in", len(bad), "files")
sys.exit(1 if bad else 0)
PY
cat "$OUT/index.txt"
