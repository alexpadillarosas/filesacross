#!/usr/bin/env bash
# Runs start.sh as on a new computer: a copy of the project's files, nothing installed or built, and
# an empty database. It has its own ports and its own Compose project, so it never touches the
# database or the programs of a developer.
set -u
cd "$(dirname "$0")/.." || exit 1
. scripts/lib.sh

export FILESACROSS_COMPOSE_PROJECT=filesacross-start-check
export FILESACROSS_HTTP_PORT=18082 FILESACROSS_DB_PORT=24331 FILESACROSS_STORE_PORT=24334
export FILESACROSS_STAFF_ORIGIN=http://app.localhost:15193
export FILESACROSS_VISITOR_ORIGIN=http://secure.localhost:15194
. dev/settings.sh

# Not inside the project, because Tailwind skips folders that Git ignores.
work=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-start.XXXXXX") || exit 1
starter=""
clean_up() {
  trap '' INT TERM
  trap - EXIT
  if [ -n "$starter" ]; then
    kill "$starter" 2>/dev/null
    wait "$starter" 2>/dev/null
  fi
  compose down --volumes --timeout 2 >/dev/null 2>&1
  rm -rf "$work"
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

compose down --volumes --timeout 2 >/dev/null 2>&1
git ls-files --cached --others --exclude-standard -z |
  while IFS= read -r -d '' file; do
    if [ -f "$file" ]; then printf '%s\0' "$file"; fi
  done | tar --null -T - -cf - | tar -xf - -C "$work" || fail "The files could not be copied."

"$work/start.sh" >"$work/start.log" 2>&1 </dev/null &
starter=$!
problem() {
  cat "$work/start.log"
  fail "" "$1"
}

limit=$((SECONDS + 300))
until grep -q '^Ready' "$work/start.log"; do
  kill -0 "$starter" 2>/dev/null || problem "start.sh stopped by itself."
  [ "$SECONDS" -lt "$limit" ] || problem "start.sh was not ready within 5 minutes."
  sleep 1
done

npx playwright test --project start --global-timeout 180000 || problem "The pages did not show the running system."

# The command from README.md. Its link is not shown here.
echo robin.invented@clinic.example | "$work/scripts/account.sh" >"$work/account.log" 2>&1
grep -qE "^  $FILESACROSS_STAFF_ORIGIN/set-up#[A-Za-z0-9_-]{43}\$" "$work/account.log" ||
  problem "scripts/account.sh gave no link."

kill -TERM "$starter"
wait "$starter"
[ $? -eq 143 ] || problem "start.sh did not end because of the signal."
starter=""
[ -z "$(compose ps --status running -q)" ] || problem "start.sh left its database or its store running."
for port in "$FILESACROSS_HTTP_PORT" "$FILESACROSS_DB_PORT" "$FILESACROSS_STORE_PORT" 15193 15194; do
  (need_free_port "$port") 2>/dev/null || problem "start.sh left a program running on port $port."
done
say "start.sh starts everything, and stops what it started"
