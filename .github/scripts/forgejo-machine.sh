#!/usr/bin/env bash
# Makes this machine, a fresh runner with Ubuntu 26.04 that is thrown away afterwards, one the Forgejo scenario can drive:
# Porelo from its channel, the forgejo adapter of this Build, and an account reached over SSH that holds the stub agent.
# usage: forgejo-machine.sh <account> <snapshots|releases> <adapter .deb> <public SSH key file>   (as root)
set -euo pipefail

fail() {
    echo "::error::$*" >&2
    exit 1
}

[ "$#" = 4 ] || fail "usage: forgejo-machine.sh <account> <snapshots|releases> <adapter .deb> <public SSH key file>"
account=$1
channel=$2
deb=$(realpath -e -- "$3")
public_key=$(realpath -e -- "$4")
case $channel in snapshots | releases) ;; *) fail "'$channel' is no channel" ;; esac
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
fetch=$here/../actions/porelo-fetch
# shellcheck source=../actions/porelo-fetch/pinned.sh
. "$fetch/pinned.sh"
! id "$account" >/dev/null 2>&1 || fail "the account $account exists already"
work=$(mktemp -d)
# apt reads a package by its own account.
chmod 0755 "$work"
trap 'rm -rf "$work"' EXIT

artifactory=https://fuinorg.jfrog.io/artifactory
fingerprint=BF27A2FA637F505CAFBE431768D19D175D904415
pinned_retry --attempt 60 "the key of Porelo's packages" \
    curl -fsSL -o "$work/porelo.asc" "$artifactory/api/security/keypair/porelo-packages/public"
# The first key alone is compared, so a second one beside it is refused.
keys=$(gpg --show-keys --with-colons "$work/porelo.asc")
[ "$(grep -c '^pub:' <<<"$keys")" = 1 ] || fail "what Artifactory serves is not one key"
grep -q "^fpr:::::::::$fingerprint:" <<<"$keys" || fail "the key of Porelo's packages is not $fingerprint"
gpg --dearmor <"$work/porelo.asc" >/usr/share/keyrings/porelo.gpg
echo "deb [signed-by=/usr/share/keyrings/porelo.gpg] $artifactory/porelo-dist-deb $channel main" \
    >/etc/apt/sources.list.d/porelo.list

bash "$fetch/porelo-packages.sh" mirrors ubuntu-26.04
# An index that could not be read is an error here; apt itself only warns.
pinned_retry --attempt 300 "the package lists" apt-get update -qq -o APT::Update::Error-Mode=any
install -m 0644 "$deb" "$work/adapter.deb"
pinned_retry --attempt 600 "Porelo and what the scenario needs" \
    env NEEDRESTART_SUSPEND=1 DEBIAN_FRONTEND=noninteractive \
    apt-get install -y -qq porelo "$work/adapter.deb" openssh-server openssl skopeo acl
version=$(dpkg-query -W -f='${Version}' porelo)
# The adapter this Build made, never a published one that sorts above it.
dpkg-deb -x "$deb" "$work/adapter"
cmp "$work/adapter/usr/libexec/porelo/adapters/forgejo/adapter" /usr/libexec/porelo/adapters/forgejo/adapter \
    || fail "the installed forgejo adapter is not the one of ${deb##*/}"
echo "porelo $version, with the forgejo adapter of ${deb##*/}"

# A runner gives every account settings of its own there, such as another JDK and the runner's folders.
echo 'PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"' >/etc/environment
# Podman would hand the runner's default rights on /home on to the images Porelo builds, and Porelo starts no task whose
# /etc others than root can write.
setfacl --remove-default /home
useradd --create-home --shell /bin/bash "$account"
# Its daemons and the forge are services of the account, which run without a session only while it lingers.
loginctl enable-linger "$account"
home=$(getent passwd "$account" | cut -d: -f6)
install -d -m 0700 -o "$account" -g "$account" "$home/.ssh"
install -m 0600 -o "$account" -g "$account" "$public_key" "$home/.ssh/authorized_keys"
systemctl start ssh

# No package index holds the stub agent: it lies in a folder of its own, by Porelo's version.
stubs=porelo-dist-test/porelo-agent-stub
pinned_retry --attempt 60 "the versions of the stub agent" \
    curl -fsSL -o "$work/stubs" "$artifactory/api/storage/$stubs"
stub=$(bash "$here/stub-version.sh" "$version" <"$work/stubs")
pinned_retry --attempt 60 "the digest of the stub agent" \
    curl -fsSL -o "$work/stub.sha256" "$artifactory/$stubs/$stub/porelo-agent-stub.sha256"
sha256=$(tr -d '[:space:]' <"$work/stub.sha256")
[[ $sha256 =~ ^[0-9a-f]{64}$ ]] || fail "Artifactory names no digest of the stub agent $stub"
pinned_fetch "$artifactory/$stubs/$stub/porelo-agent-stub" "$sha256" "$work/stub"
share=$home/.local/share/porelo
runuser -u "$account" -- mkdir -p "$share/adapters/stub" "$share/providers"
chmod 0755 "$share/adapters" "$share/adapters/stub"
install -m 0755 -o "$account" -g "$account" "$work/stub" "$share/adapters/stub/adapter"
install -m 0644 -o "$account" -g "$account" \
    "$here/../../acceptance/src/test/resources/org/fuin/porelo/adapters/acceptance/forgejo/provider-a.yaml" \
    "$share/providers/provider-a.yaml"
echo "the account $account, with the stub agent $stub"
