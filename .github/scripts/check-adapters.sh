#!/usr/bin/env bash
# What the adapters' packages hold: the architecture of the machine that built them, each adapter where Porelo finds it,
# and executables that describe what this repository says they serve.
# usage: check-adapters.sh [--install] (from the checkout's root, after the packages were built; --install also installs
# every package on this machine, with sudo, and asks the installed adapters)
set -euo pipefail

fail() {
    echo "::error::$*" >&2
    exit 1
}

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
install=${1:-}
[ -z "$install" ] || [ "$install" = --install ] || fail "check-adapters.sh takes --install alone, not '$install'"
machine=$(uname -m)
case $machine in
    x86_64) deb_arch=amd64 ;;
    aarch64) deb_arch=arm64 ;;
    *) fail "no package is built on $machine" ;;
esac
shopt -s nullglob
debs=()
rpms=()
for forge in github forgejo; do
    deb=(adapters/"$forge"/target/*.deb)
    rpm=(adapters/"$forge"/target/*.rpm)
    [ "${#deb[@]} ${#rpm[@]}" = "1 1" ] \
        || fail "one .deb and one .rpm of $forge were expected, not ${#deb[@]} and ${#rpm[@]}"
    got=$(dpkg-deb -f "${deb[0]}" Architecture)
    [ "$got" = "$deb_arch" ] || fail "${deb[0]##*/} is for $got, this machine is $deb_arch"
    [[ ${deb[0]} = *_"$deb_arch".deb ]] || fail "${deb[0]##*/} is not named for $deb_arch"
    got=$(rpm -qp --qf '%{ARCH}' "${rpm[0]}")
    [ "$got" = "$machine" ] || fail "${rpm[0]##*/} is for $got, this machine is $machine"
    # Porelo runs only adapters/<name>/adapter, <name> the one the describe answers.
    path=/usr/libexec/porelo/adapters/$forge/adapter
    files=$(dpkg-deb -c "${deb[0]}" | awk '{print $6}')
    grep -qx ".$path" <<<"$files" || fail "${deb[0]##*/} holds no $path"
    files=$(rpm -qlp "${rpm[0]}")
    grep -qx "$path" <<<"$files" || fail "${rpm[0]##*/} holds no $path"
    debs+=("${deb[0]}")
    rpms+=("$PWD/${rpm[0]}")
done

describe() { # <where the adapters lie>
    python3 -I "$here/check-describe.py" "$1/github/adapter" "$1/forgejo/adapter"
}

python3 -I "$here/check-describe.py" adapters/github/target/porelo-adapter-github \
    adapters/forgejo/target/porelo-adapter-forgejo
[ -n "$install" ] || exit 0
# Of what they depend on only porelo itself is not here.
sudo dpkg -i --ignore-depends=porelo "${debs[@]}"
describe /usr/libexec/porelo/adapters
root=$(mktemp -d)
sudo rpm --root "$root" -i --nodeps "${rpms[@]}"
describe "$root/usr/libexec/porelo/adapters"
