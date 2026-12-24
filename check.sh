#!/usr/bin/env bash
# Runs the checks, several at the same time, and reports every failure at the end.
#   ./check.sh                 all checks
#   ./check.sh lint browsers   only these
set -u
cd "$(dirname "$0")" || exit 1
. scripts/lib.sh

ALL="format lint types css modules versions app-tests size java-format java api browsers secrets libraries"
CHECKS=${*:-$ALL}

for check in $CHECKS; do
  case " $ALL " in
    *" $check "*) ;;
    *) fail "Unknown check: $check. Choose from: $ALL" ;;
  esac
done

wanted() { for name in "$@"; do case " $CHECKS " in *" $name "*) return 0 ;; esac; done; return 1; }

run_check() {
  case $1 in
    format) npm run --silent format:check ;;
    lint) npm run --silent lint ;;
    types) npm run --silent types ;;
    css) npm run --silent lint:css ;;
    modules) npm run --silent modules ;;
    versions) npm run --silent versions ;;
    app-tests) npm run --silent test ;;
    # The real addresses, because a production build refuses others.
    size) FILESACROSS_STAFF_ORIGIN=https://app.filesacross.com \
      FILESACROSS_VISITOR_ORIGIN=https://secure.filesacross.com \
      npm run --silent build && npm run --silent size ;;
    java-format) ./mvnw --batch-mode --quiet spotless:check ;;
    java) scripts/check-java.sh ;;
    api) API_DOCUMENTS=target/checked/openapi npm run --silent api:check ;;
    browsers) scripts/e2e.sh target/checked/quarkus-app ;;
    secrets) scripts/check-secrets.sh ;;
    libraries) scripts/check-libraries.sh ;;
  esac
}

NODE_CHECKS="format lint types css modules versions app-tests size api browsers"
# shellcheck disable=SC2086 # a list of names
if wanted $NODE_CHECKS; then
  need_node
  install_libraries || fail "The libraries could not be installed."
fi
wanted java-format java api browsers libraries && need_java
wanted java browsers secrets libraries && need_docker
if wanted api browsers; then
  # A copy, because the Java tests build the package again while the browsers use it.
  ./mvnw --batch-mode --quiet -DskipTests package || fail "The server could not be built."
  rm -rf target/checked && mkdir -p target/checked &&
    cp -R server/target/quarkus-app server/target/openapi target/checked/ || exit 1
fi

LOGS=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-check.XXXXXX") || exit 1
RUNNING=""
stop_checks() {
  trap - EXIT
  trap '' INT TERM
  for pid in $RUNNING; do kill "$pid" 2>/dev/null; done
  wait
  rm -rf "$LOGS"
}
trap stop_checks EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

for check in $CHECKS; do
  (
    trap 'kill $(jobs -p) 2>/dev/null; wait' TERM
    run_check "$check" >"$LOGS/$check.log" 2>&1 </dev/null &
    wait $!
    echo $? >"$LOGS/$check.result"
  ) &
  RUNNING="$RUNNING $!"
done
say "Running: $CHECKS"
wait
RUNNING=""

failed=""
for check in $CHECKS; do
  if [ "$(cat "$LOGS/$check.result" 2>/dev/null)" != 0 ]; then
    failed="$failed $check"
    say "" "===== $check failed =====" "$(cat "$LOGS/$check.log")"
  fi
done

say ""
for check in $CHECKS; do
  case " $failed " in
    *" $check "*) say "FAILED  $check" ;;
    *) say "passed  $check" ;;
  esac
done
[ -z "$failed" ]
