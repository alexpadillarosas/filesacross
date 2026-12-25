#!/usr/bin/env bash
# Browser tests of the public website. No server and no database run, because it needs none.
set -u
cd "$(dirname "$0")/.." || exit 1
. scripts/lib.sh

need_node
need_free_port 15213
trap stop_programs EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# The drafts, on every computer in the same way.
unset FILESACROSS_LEGAL_NAME FILESACROSS_CONTACT_EMAIL FILESACROSS_REQUEST_PERIOD FILESACROSS_EMAIL_PERIOD
OUTPUT=$PWD/target/website-e2e
export FILESACROSS_WEBSITE=http://127.0.0.1:15213

vite() { node node_modules/vite/bin/vite.js "$@"; }
build() {
  vite build "$@" --config website/vite.config.ts --emptyOutDir --logLevel warn ||
    fail "The website could not be built."
}
build website --outDir "$OUTPUT"
build website/first --mode first --outDir "$OUTPUT/first"
# Once more with values, as they will be online. Long ones, because they must fit a small phone.
export FILESACROSS_LEGAL_NAME="Invented Transfers of Patient Records Australia and Partners Pty Ltd"
export FILESACROSS_CONTACT_EMAIL="questions.about.patient-records@invented-transfers-of-patient-records.example"
export FILESACROSS_REQUEST_PERIOD="10 years" FILESACROSS_EMAIL_PERIOD="18 months"
build website --base /filled/ --outDir "$OUTPUT/filled"
build website/first --mode first --outDir "$OUTPUT/filled/first"

start_program node node_modules/vite/bin/vite.js preview website --outDir "$OUTPUT" --logLevel warn
wait_for "$FILESACROSS_WEBSITE/index.html" 30
npx playwright test --project 'website chromium' --project 'website firefox' \
  --project 'website webkit' --global-timeout 900000
