#!/usr/bin/env bash
# Refuses to publish anything but the adapters' .deb and .rpm of each architecture named and the providers' of all, every
# one at the same version, so a channel never holds one architecture of a version without the other.
# usage: packages-complete.sh <directory> <architecture>... (as Debian names them, amd64 among them; the directory holds
# a folder of each, with the checkout's paths)
set -euo pipefail
shopt -s nullglob

fail() {
    echo "::error::$*; nothing is published" >&2
    exit 1
}

root=${1:-}
[ "$#" -ge 2 ] || fail "usage: packages-complete.sh <directory> <architecture>..."
shift
case " $* " in *' amd64 '*) ;; *) fail "amd64 is not among the architectures '$*'" ;; esac
for folder in "$root"/*/; do
    folder=$(basename "$folder")
    case " $* " in *" $folder "*) ;; *) fail "packages of $folder were not expected" ;; esac
done

version=
check() { # <folder of the packages> <package> <the .deb's architecture> <the .rpm's>
    local deb=("$1"/target/*.deb) rpm=("$1"/target/*.rpm) got
    [ "${#deb[@]} ${#rpm[@]}" = "1 1" ] \
        || fail "one .deb and one .rpm of $2 for $3 were expected, not ${#deb[@]} and ${#rpm[@]}"
    : "${version:=$(dpkg-deb -f "${deb[0]}" Version)}"
    [ -n "$version" ] || fail "${deb[0]##*/} names no version"
    got=$(dpkg-deb -f "${deb[0]}" Package)/$(dpkg-deb -f "${deb[0]}" Architecture)/$(dpkg-deb -f "${deb[0]}" Version)
    [ "$got" = "$2/$3/$version" ] || fail "${deb[0]##*/} is $got, not $2/$3/$version"
    [ "${rpm[0]##*/}" = "$2-$version-1.$4.rpm" ] || fail "the .rpm is ${rpm[0]##*/}, not $2-$version-1.$4.rpm"
    echo "  $got and ${rpm[0]##*/}"
}

for arch in "$@"; do
    case "$arch" in
        amd64) rpm_arch=x86_64 ;;
        arm64) rpm_arch=aarch64 ;;
        *) fail "the architecture $arch is unknown" ;;
    esac
    for forge in github forgejo; do
        check "$root/$arch/adapters/$forge" "porelo-adapter-$forge" "$arch" "$rpm_arch"
    done
done
check "$root/amd64/providers" porelo-providers all noarch
