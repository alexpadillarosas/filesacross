#!/usr/bin/env bash
# Browser tests of the finished apps and the packaged server, with their own database and ports, so
# they can run beside start.sh. Needs server/target/quarkus-app, or a copy named in $1.
set -u
cd "$(dirname "$0")/.." || exit 1
. scripts/lib.sh

export FILESACROSS_COMPOSE_PROJECT=filesacross-e2e
export FILESACROSS_HTTP_PORT=18081 FILESACROSS_DB_PORT=54330
export FILESACROSS_STAFF_ORIGIN=http://app.localhost:15183
export FILESACROSS_VISITOR_ORIGIN=http://secure.localhost:15184
export FILESACROSS_EMAIL=$PWD/target/e2e/emails
. dev/settings.sh

SERVER=${1:-server/target/quarkus-app}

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
  compose down --volumes --timeout 2 >/dev/null 2>&1
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

compose down --volumes --timeout 2 >/dev/null 2>&1
start_database
migrate "$SERVER" || fail "The database structure could not be updated."
OUTPUT="$PWD/target/e2e"
rm -rf "$OUTPUT" && mkdir -p "$OUTPUT"
start_program java -jar "$SERVER/quarkus-run.jar" >"$OUTPUT/server.log" 2>&1
# The browser tests run the private command, and write down every invented secret that they use.
export FILESACROSS_SERVER=$SERVER FILESACROSS_KNOWN_SECRETS="$OUTPUT/known-secrets.txt"

vite() { node node_modules/vite/bin/vite.js "$@"; }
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
# None of the secrets may be in the log of the server (Q-15).
scripts/check-logs.sh "$FILESACROSS_KNOWN_SECRETS" "$OUTPUT/server.log" || result=1
[ "$result" -eq 0 ] || tail -n 40 "$OUTPUT/server.log"
exit $result
