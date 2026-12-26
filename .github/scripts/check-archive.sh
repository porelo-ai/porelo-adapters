#!/usr/bin/env bash
# What the archive of all adapters holds on the system it was built on: exactly the files named here with their modes,
# unpacked into a folder of its own, and programs that describe what this repository says they serve.
# usage: check-archive.sh <version> (from the checkout's root, after -Pnative,archive verify)
set -euo pipefail

fail() {
    echo "::error::$*" >&2
    exit 1
}

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
version=${1:-}
[ -n "$version" ] || fail "usage: check-archive.sh <version>"
case $(uname -s)-$(uname -m) in
    Darwin-arm64) name=macos-arm64.tar.gz exe='' ;;
    MINGW*-x86_64 | MSYS*-x86_64) name=windows-x64.zip exe=.exe ;;
    *) fail "no archive is built on $(uname -s) $(uname -m)" ;;
esac
archive=adapters/archive/target/porelo-adapters-$version-$name
[ -f "$archive" ] || fail "$archive is not there"
python=$(command -v python3 || command -v python) || fail "this machine has no Python"

"$python" -I -X utf8 - "$archive" "$exe" <<'PY'
import sys, tarfile, zipfile

archive, exe = sys.argv[1:]
texts = ["LICENSE", "LICENSE-LGPL-3.0", "LICENSE-Apache-2.0", "github/THIRD-PARTY-NOTICES", "forgejo/THIRD-PARTY-NOTICES"]
wanted = {f"adapters/{forge}/adapter{exe}": 0o755 for forge in ("github", "forgejo")}
wanted |= {f"licenses/porelo-adapters/{text}": 0o644 for text in texts}
if archive.endswith(".zip"):
    with zipfile.ZipFile(archive) as file:
        entries = [(e.filename, e.external_attr >> 16 & 0o7777, e.file_size) for e in file.infolist() if not e.is_dir()]
        assert file.testzip() is None, "a damaged entry"
else:
    with tarfile.open(archive) as file:
        members = file.getmembers()
    strange = [m.name for m in members if not (m.isreg() or m.isdir())]
    assert not strange, f"neither files nor folders: {strange}"
    entries = [(m.name, m.mode & 0o7777, m.size) for m in members if m.isreg()]
names = [name for name, _, _ in entries]
assert sorted(names) == sorted(wanted), f"holds {sorted(names)}, not {sorted(wanted)}"
for name, mode, size in entries:
    assert size > 0, f"{name} is empty"
    assert mode == wanted[name], f"{name} has the mode {mode:o}, not {wanted[name]:o}"
print(f"{archive} holds its {len(names)} files")
PY

unpacked=$(mktemp -d)
case $archive in
    # Git Bash has no unzip, and Windows' own tar opens a zip.
    *.zip)
        "$(cygpath -u "$SYSTEMROOT")/System32/tar.exe" -xf "$(cygpath -m "$archive")" -C "$(cygpath -m "$unpacked")"
        unpacked=$(cygpath -m "$unpacked")
        ;;
    *) tar -xzf "$archive" -C "$unpacked" ;;
esac
"$python" -I -X utf8 "$here/check-describe.py" "$unpacked/adapters/github/adapter$exe" "$unpacked/adapters/forgejo/adapter$exe"
