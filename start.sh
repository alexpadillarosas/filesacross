#!/usr/bin/env bash
# Starts everything on this computer: PostgreSQL, a store for files, the server, staff-app and secure-app.
# Press Ctrl-C to stop what it started.
set -u
cd "$(dirname "$0")" || exit 1
. scripts/lib.sh
. dev/settings.sh

need_java
need_node
need_python
need_docker
need_free_port "$FILESACROSS_HTTP_PORT"
need_free_port "$(port_of "$FILESACROSS_STAFF_ORIGIN")"
need_free_port "$(port_of "$FILESACROSS_VISITOR_ORIGIN")"

stop_all() {
  trap '' INT TERM
  trap - EXIT
  say "" "Stopping"
  stop_programs
  [ -z "$DATABASE_STARTED" ] || compose stop --timeout 10 database
  [ -z "$STORE_STARTED" ] || compose stop --timeout 10 store
}
trap stop_all EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

say "Preparing the libraries and the server"
install_libraries || fail "The libraries could not be installed."
./mvnw --batch-mode --quiet -DskipTests package || fail "The server could not be built."

start_database
start_store
create_roles || fail "The database roles could not be updated."
migrate server/target/quarkus-app || fail "The database structure could not be updated."

start_program java -jar server/target/quarkus-app/quarkus-run.jar
start_program node node_modules/vite/bin/vite.js staff-app --clearScreen false
start_program node node_modules/vite/bin/vite.js secure-app --clearScreen false
wait_for "$FILESACROSS_STAFF_ORIGIN/api/staff/status" 60
wait_for "$FILESACROSS_VISITOR_ORIGIN/api/visitor/status" 60

say "" "Ready. Open in a browser:" \
  "  Staff:    $FILESACROSS_STAFF_ORIGIN" \
  "  Visitors: $FILESACROSS_VISITOR_ORIGIN" \
  "Press Ctrl-C to stop."

while all_programs_run; do
  sleep 1
done
fail "One of the programs stopped by itself. See the messages above."
