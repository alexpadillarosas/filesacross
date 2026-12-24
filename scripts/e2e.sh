#!/usr/bin/env bash
# Browser tests of the finished apps and the packaged server, with their own database and ports, so
# they can run beside start.sh. Needs server/target/quarkus-app, or a copy named in $1.
set -u
cd "$(dirname "$0")/.." || exit 1
. scripts/lib.sh

export FILESACROSS_HTTP_PORT=18081 FILESACROSS_DB_PORT=54330
export FILESACROSS_STAFF_ORIGIN=http://app.localhost:15183
export FILESACROSS_VISITOR_ORIGIN=http://secure.localhost:15184
. dev/settings.sh

SERVER=${1:-server/target/quarkus-app}
export E2E_COMPOSE_PROJECT=filesacross-e2e

need_java
need_node
need_docker
for port in "$FILESACROSS_HTTP_PORT" 15183 15184; do
  need_free_port "$port"
done

clean_up() {
  trap '' INT TERM
  trap - EXIT
  stop_programs
  docker compose -p "$E2E_COMPOSE_PROJECT" down --volumes --timeout 2 >/dev/null 2>&1
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

docker compose -p "$E2E_COMPOSE_PROJECT" down --volumes --timeout 2 >/dev/null 2>&1
start_database "$E2E_COMPOSE_PROJECT"
migrate "$SERVER" || fail "The database structure could not be updated."
start_program java -jar "$SERVER/quarkus-run.jar"

vite() { node node_modules/vite/bin/vite.js "$@"; }
OUTPUT="$PWD/target/e2e"
for app in staff-app secure-app; do
  # Its own folder: "npm run build" makes the production version in dist/.
  vite build "$app" --mode e2e --outDir "$OUTPUT/$app" --emptyOutDir --logLevel warn ||
    fail "$app could not be built."
  start_program node node_modules/vite/bin/vite.js preview "$app" --outDir "$OUTPUT/$app"
done
wait_for "$FILESACROSS_STAFF_ORIGIN/api/staff/status" 60
wait_for "$FILESACROSS_VISITOR_ORIGIN/api/visitor/status" 60

# Two runs, because the second one stops the database. It runs even when the first one fails.
result=0
npx playwright test --project running || result=1
npx playwright test --project outage || result=1
exit $result
