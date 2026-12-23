#!/usr/bin/env bash
# The distribution packages a tool needs, as sorted <name>=<version> lines at the versions the archive offers now. The
# package status is empty, so the list holds every package apt installs with them, whatever this machine has already.
# usage: package-list.sh <distribution> <package>... (a root or sudo caller; the machine must be that distribution)
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=../actions/porelo-fetch/pinned.sh
. "$here/../actions/porelo-fetch/pinned.sh"

list_root() {
    if [ "$(id -u)" -eq 0 ]; then "$@"; else sudo "$@"; fi
}

distribution=$1
shift
[ $# -gt 0 ] || { echo "::error::package-list.sh names no package" >&2; exit 1; }
bash "$here/../actions/porelo-fetch/porelo-packages.sh" mirrors "$distribution" >&2
# The distribution's own source alone: a runner names others, whose packages no other machine would have.
lists=$(mktemp -d)
trap 'list_root rm -rf -- "$lists"' EXIT
mkdir -p "$lists/partial"
only=(-o "Dir::Etc::sourcelist=/etc/apt/sources.list.d/ubuntu.sources" -o Dir::Etc::sourceparts=/dev/null
    -o "Dir::State::lists=$lists" -o APT::Sandbox::User=root)
pinned_retry "apt's lists" list_root apt-get update -qq -o APT::Update::Error-Mode=any "${only[@]}" >&2
simulated=$(apt-get -s -qq --no-install-recommends "${only[@]}" -o Dir::State::status=/dev/null install "$@")
pins=
pattern='^Inst ([^ :]+)(:[a-z0-9]+)? (\[[^]]*\] )?\(([^ ]+) '
while IFS= read -r line; do
    case $line in
        'Inst '*)
            if ! [[ $line =~ $pattern ]]; then
                echo "::error::apt simulates an install this cannot read: '$line'" >&2
                exit 1
            fi
            pins+="${BASH_REMATCH[1]}=${BASH_REMATCH[4]}"$'\n'
            ;;
    esac
done <<<"$simulated"
[ -n "$pins" ] || { echo "::error::apt installs nothing for $*" >&2; exit 1; }
printf '%s' "$pins" | LC_ALL=C sort -u
