#!/usr/bin/env bash
# Runs the checks, several at the same time, and reports every failure at the end.
#   ./check.sh                 all checks
#   ./check.sh lint browsers   only these
set -u
cd "$(dirname "$0")" || exit 1
. scripts/lib.sh

# The slow ones first, so that they don't wait for a free place. Java comes last of these, because it
# needs the most, and pages in a browser would then answer too late.
ALL="browsers release backup start website java app-tests proxy upload format lint types css colours modules versions size java-format api secrets libraries infra migrations"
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
    colours) node scripts/check-colours.mjs ;;
    modules) npm run --silent modules ;;
    versions) npm run --silent versions ;;
    app-tests) npm run --silent test ;;
    size) npm run --silent size ;;
    java-format) ./mvnw --batch-mode --quiet spotless:check ;;
    java) scripts/check-java.sh ;;
    api) API_DOCUMENTS=target/checked/openapi npm run --silent api:check ;;
    browsers) scripts/e2e.sh target/checked/quarkus-app ;;
    start) scripts/check-start.sh ;;
    secrets) scripts/check-secrets.sh ;;
    libraries) scripts/check-libraries.sh ;;
    infra) scripts/check-infra.sh ;;
    migrations) node scripts/check-migrations.mjs ;;
    proxy) node --test infra/tests/proxy.check.mjs ;;
    upload) node --test infra/tests/upload-test.check.mjs ;;
    backup) infra/tests/check-backup.sh target/checked/quarkus-app ;;
    release) infra/tests/check-release.sh target/checked/quarkus-app ;;
    website) scripts/website.sh ;;
  esac
}

# What each check needs. When something is missing, only the checks that need it fail.
needs() {
  case $1 in
    java-format) echo java ;;
    # A test of the store reads the rights from the file for AWS, with a library.
    java) echo java node docker packages ;;
    api) echo java node packages server ;;
    browsers) echo java node docker packages server ;;
    start) echo java node docker packages ;;
    size) echo node packages pages ;;
    infra) echo docker ;;
    migrations) echo node packages ;;
    proxy | upload) echo node packages docker ;;
    release | backup) echo java node docker packages server pages ;;
    secrets) echo docker ;;
    libraries) echo java node docker ;;
    *) echo node packages ;;
  esac
}

get_ready() {
  case $1 in
    java) need_java ;;
    node) need_node ;;
    docker) need_docker ;;
    packages) install_libraries || fail "The libraries could not be installed." ;;
    # A copy, because the Java tests build the package again while the browsers use it.
    server)
      ./mvnw --batch-mode --quiet -DskipTests package || fail "The server could not be built."
      rm -rf target/checked && mkdir -p target/checked &&
        cp -R server/target/quarkus-app server/target/openapi target/checked/
      ;;
    # The real addresses, because a production build refuses others.
    pages)
      FILESACROSS_STAFF_ORIGIN=https://app.filesacross.com \
        FILESACROSS_VISITOR_ORIGIN=https://secure.filesacross.com \
        npm run --silent build || fail "The pages could not be built."
      ;;
  esac
}

LOGS=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-check.XXXXXX") || exit 1
RUNNING=""

# Each program that start_group starts leads its own group, so stopping reaches its children too.
set -m
start_group() {
  "$@" </dev/null &
  RUNNING="$RUNNING $!"
}
stop_checks() {
  trap - EXIT
  trap '' INT TERM
  for group in $RUNNING; do kill -TERM -- "-$group" 2>/dev/null; done
  # They remove their own containers first. That takes a few seconds.
  limit=$((SECONDS + 40))
  for group in $RUNNING; do
    while kill -0 -- "-$group" 2>/dev/null && [ "$SECONDS" -lt "$limit" ]; do sleep 0.2; done
    kill -KILL -- "-$group" 2>/dev/null
  done
  rm -rf "$LOGS"
}
trap stop_checks EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# $1: file for the result, then the command
keep_result() {
  file=$1 began=$SECONDS
  shift
  ("$@") >"$file.log" 2>&1
  ended=$?
  echo "$((SECONDS - began)) s" >"$file.time"
  echo "$ended" >"$file.result"
}
result_of() { cat "$LOGS/$1.result" 2>/dev/null || echo unknown; }

for need in java node docker packages pages server; do
  for check in $CHECKS; do
    case " $(needs "$check") " in
      *" $need "*)
        blocked=""
        [ "$need" = pages ] && [ "$(result_of ready-packages)" != 0 ] && blocked=packages
        [ "$need" = packages ] && [ "$(result_of ready-node)" != 0 ] && blocked=node
        [ "$need" = server ] && [ "$(result_of ready-java)" != 0 ] && blocked=java
        if [ -z "$blocked" ]; then
          start_group keep_result "$LOGS/ready-$need" get_ready "$need"
          wait "$!"
        else
          cp "$LOGS/ready-$blocked.log" "$LOGS/ready-$need.log"
        fi
        break
        ;;
    esac
  done
done

say "Running: $CHECKS"
# How many run at the same time. All at once would overload the computer, and then pages answer so
# late that tests with a real browser or server fail. So of those with containers, browsers or a
# server of their own only two run together, with a few small ones beside them.
BIG=" release backup java browsers start website upload "
CORES=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
SMALL_PLACES=${FILESACROSS_CHECKS_AT_ONCE:-$((CORES > 8 ? CORES / 8 : 2))}
BIG_PLACES=$((SMALL_PLACES > 1 ? 2 : 1))

size_of() { case $BIG in *" $1 "*) echo big ;; *) echo small ;; esac; }
# $1: big or small
has_place() {
  unfinished=0
  for name in $STARTED; do
    [ "$(size_of "$name")" = "$1" ] && [ ! -e "$LOGS/$name.result" ] && unfinished=$((unfinished + 1))
  done
  if [ "$1" = big ]; then [ "$unfinished" -lt "$BIG_PLACES" ]; else [ "$unfinished" -lt "$SMALL_PLACES" ]; fi
}

RUNNING=""
STARTED=""
WAITING=""
for check in $CHECKS; do
  for need in $(needs "$check"); do
    if [ "$(result_of "ready-$need")" != 0 ]; then
      { say "Not run, because it needs this first:"; cat "$LOGS/ready-$need.log"; } >"$LOGS/$check.log"
      continue 2
    fi
  done
  WAITING="$WAITING $check"
done
while [ -n "$WAITING" ]; do
  later=""
  for check in $WAITING; do
    if has_place "$(size_of "$check")"; then
      start_group keep_result "$LOGS/$check" run_check "$check"
      STARTED="$STARTED $check"
    else
      later="$later $check"
    fi
  done
  WAITING=$later
  sleep 0.2
done
wait
RUNNING=""

failed=""
for check in $CHECKS; do
  if [ "$(result_of "$check")" != 0 ]; then
    failed="$failed $check"
    say "" "===== $check failed =====" "$(cat "$LOGS/$check.log")"
  fi
done

say ""
for check in $CHECKS; do
  case " $failed " in
    *" $check "*) say "FAILED  $check" ;;
    *) say "passed  $check ($(cat "$LOGS/$check.time"))" ;;
  esac
done
[ -z "$failed" ]
