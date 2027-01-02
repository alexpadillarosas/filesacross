#!/usr/bin/env bash
# Browser tests of the finished apps and the packaged server, with their own database and ports, so
# they can run beside start.sh. Needs server/target/quarkus-app, or a copy named in $1.
set -u
cd "$(dirname "$0")/.." || exit 1
. scripts/lib.sh

export FILESACROSS_COMPOSE_PROJECT=filesacross-e2e
export FILESACROSS_HTTP_PORT=18081 FILESACROSS_DB_PORT=24330 FILESACROSS_STORE_PORT=24333
export FILESACROSS_STAFF_ORIGIN=https://app.localhost:15183
export FILESACROSS_VISITOR_ORIGIN=https://secure.localhost:15184
export FILESACROSS_EMAIL=$PWD/target/e2e/emails
export FILESACROSS_FILES=$PWD/target/e2e/files
# An https page of WebKit sends nothing to an http address, so the store has a certificate, too.
export FILESACROSS_UPLOADS=https://127.0.0.1:24333/incoming
export COMPOSE_FILE=compose.yaml:e2e/compose.yaml
. dev/settings.sh

SERVER=${1:-server/target/quarkus-app}

need_java
need_node
need_python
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
# Notes of e2e/apps.ts for scripts/check-screens.mjs.
export FILESACROSS_SCREENS=$OUTPUT/screens
# When each question to the server arrived at the web server of the tests, and when it was answered.
export FILESACROSS_REQUEST_LOG=$OUTPUT/requests.log
# Made for this run only. The browsers of the tests accept it, and no other browser does.
export FILESACROSS_TEST_CERTIFICATE=$OUTPUT/certificate
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=localhost \
  -addext 'subjectAltName=DNS:localhost,DNS:*.localhost,IP:127.0.0.1' \
  -keyout "$FILESACROSS_TEST_CERTIFICATE.key" -out "$FILESACROSS_TEST_CERTIFICATE" \
  2>"$OUTPUT/certificate.log" ||
  fail "$(cat "$OUTPUT/certificate.log")" "The certificate for the tests could not be made."
# Under the names that the store looks for.
mkdir "$OUTPUT/store" && cp "$FILESACROSS_TEST_CERTIFICATE" "$OUTPUT/store/public.crt" &&
  cp "$FILESACROSS_TEST_CERTIFICATE.key" "$OUTPUT/store/private.key" ||
  fail "The store of the tests got no certificate."
export INCOMING_CERTIFICATE=$FILESACROSS_TEST_CERTIFICATE
# One that an earlier run left behind would still use the certificate of that run.
compose rm --stop --force --volumes store >/dev/null 2>&1
[ -z "$(compose ps --all --quiet store)" ] || fail "The store of an earlier run could not be removed."
start_store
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

# Several runs, each also when an earlier one failed. The first one makes the only Super Admin, whom
# the third one needs. The fourth one ends that password, and the last one stops the database.
# Their limits are 92 minutes together. The job on GitHub has more, or it would end before the traces
# of a failure are kept.
result=0
case ${FILESACROSS_BROWSER_PART:?} in
  chrome)
    npx playwright test --project running --global-timeout 3600000 || result=1
    npx playwright test --project passkeys --global-timeout 300000 || result=1
    npx playwright test --project outage --global-timeout 120000 || result=1
    ;;
  firefox | webkit)
    npx playwright test --project "$FILESACROSS_BROWSER_PART" --global-timeout 3600000 || result=1
    ;;
  afterwards)
    # It makes the only Super Admin.
    npx playwright test --project running sign-in.spec.ts --global-timeout 1800000 || result=1
    npx playwright test --project 'firefox afterwards' --project 'webkit afterwards' \
      --global-timeout 1800000 || result=1
    ;;
esac
# The list of all screens needs every part, so the trial leaves it out.
# None of the secrets may be in the logs (Q-15). The second one has only the calls to our own server,
# without what comes after "?" and with IDs replaced, so it says nothing about addresses of uploads.
scripts/check-logs.sh "$FILESACROSS_KNOWN_SECRETS" "$OUTPUT/server.log" || result=1
if ! scripts/check-logs.sh "$FILESACROSS_KNOWN_SECRETS" "$FILESACROSS_REQUEST_LOG"; then
  result=1
elif [ "$result" -ne 0 ]; then
  # Beside the traces of the browsers, which GitHub keeps after a failure.
  mkdir -p test-results && cp "$FILESACROSS_REQUEST_LOG" test-results/
fi
scripts/check-traces.sh test-results || result=1
[ "$result" -eq 0 ] || tail -n 40 "$OUTPUT/server.log"
exit $result
