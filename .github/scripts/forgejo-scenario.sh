#!/usr/bin/env bash
# Runs the one @forgejo scenario on this machine, which forgejo-machine.sh made ready, against a Forgejo it starts in the
# suite's account and removes again. Whether the scenario ran at all is scenario-ran.py's to say.
# usage: forgejo-scenario.sh <account> <private SSH key file> <folder of the image's archive>   (from the checkout's root)
set -euo pipefail
# The token is a variable here: no inherited trace may print it.
set +x

[ "$#" = 3 ] || {
    echo "::error::usage: forgejo-scenario.sh <account> <private SSH key file> <folder of the image's archive>" >&2
    exit 1
}
account=$1
key=$2
images=$3
resources=acceptance/src/test/resources/org/fuin/porelo/adapters/acceptance/forgejo
reference=$(cat "$resources/forgejo.image")
archive=${reference##*@sha256:}.tar
work=$(mktemp -d)
sed 's/^/127.0.0.1 /' /etc/ssh/ssh_host_*_key.pub >"$work/known_hosts"

remote() { # <command>: as the suite's account, in a session as the suite's own
    ssh -F /dev/null -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes \
        -o "UserKnownHostsFile=$work/known_hosts" -i "$key" "$account@127.0.0.1" "$1"
}

finish() {
    local status=$?
    remote '[ ! -d forge ] || bash scenario/forgejo-pod.sh --remove forge' \
        || echo "::warning::the Forgejo of the scenario was not removed"
    rm -rf "$work"
    exit "$status"
}
trap finish EXIT

# Copied, since the account may not read the runner's folders.
remote 'mkdir scenario'
tar -cf - -C .github/actions porelo-fetch -C "$PWD/$resources" forgejo-pod.sh -C "$images" "$archive" \
    | remote 'tar -xf - -C scenario'
remote "bash scenario/porelo-fetch/porelo-image.sh load '$reference' scenario"
remote 'bash scenario/forgejo-pod.sh forge'

PORELO_FORGEJO_TEST_TOKEN=$(remote 'cat forge/token')
echo "::add-mask::$PORELO_FORGEJO_TEST_TOKEN"
PORELO_FORGEJO_URL=$(remote 'cat forge/url')
PORELO_FORGEJO_TEST_OWNER=$(remote 'cat forge/owner')
PORELO_FORGEJO_CA=$work/ca.pem
remote 'cat forge/ca.pem' >"$PORELO_FORGEJO_CA"
export PORELO_FORGEJO_TEST_TOKEN PORELO_FORGEJO_URL PORELO_FORGEJO_TEST_OWNER PORELO_FORGEJO_CA

# A report of an earlier run would pass for this one's.
rm -rf acceptance/target/failsafe-reports
./mvnw -B -U -s settings.xml -pl acceptance verify \
    -Dit.test=AcceptanceIT -Dfailsafe.failIfNoSpecifiedTests=false \
    -Dporelo.acceptance.host=127.0.0.1 -Dporelo.acceptance.user="$account" -Dporelo.acceptance.key="$key" \
    -Dporelo.acceptance.hostkey="$(cut -d' ' -f1,2 /etc/ssh/ssh_host_ed25519_key.pub)" \
    -Dcucumber.filter.tags=@forgejo \
    -Dcucumber.features=classpath:org/fuin/porelo/adapters/acceptance/gate/pr-review-forgejo.feature
