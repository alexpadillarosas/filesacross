#!/usr/bin/env bash
# Creates the Super Admin of this computer, while start.sh runs. It asks for an invented email address
# and shows a link that works once.
#   scripts/account.sh           creates the account
#   scripts/account.sh --reset   stops its password, authenticator app and sessions, for a new set-up
set -u
cd "$(dirname "$0")/.." || exit 1
. scripts/lib.sh
. dev/settings.sh

need_java
[ -f server/target/quarkus-app/quarkus-run.jar ] || fail "Run ./start.sh first, and keep it running."
exec java -jar server/target/quarkus-app/quarkus-run.jar account "$@"
