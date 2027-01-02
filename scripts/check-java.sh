#!/usr/bin/env bash
# Runs all Java tests, the test of the finished package and the coverage rule. A failing test does
# not stop the others (Q-33), so the reports decide at the end.
# GitHub runs it in parts at the same time, which together are all of it:
#   FILESACROSS_JAVA_PART=3/8    the third of eight parts of the server's tests
#   FILESACROSS_JAVA_PART=rest/8 everything else, and then the coverage of all parts together, which
#                                are in part-1/target to part-8/target
set -u
cd "$(dirname "$0")/.." || exit 1

# Results of an earlier run must not count.
rm -rf ./*/target/surefire-reports ./*/target/failsafe-reports ./{core,transfers,server}/target/jacoco-quarkus.exec \
  server/target/known-secrets.txt target/java.log
mkdir -p target

PART=${FILESACROSS_JAVA_PART:-}
parts=${PART#*/}
own=""
case $PART in
  "") set -- verify ;;
  rest/*)
    for number in $(seq 1 "$parts"); do
      [ -s "part-$number/target/jacoco-quarkus.exec" ] || { echo "Part $number is missing." >&2; exit 1; }
    done
    set -- verify '-Dtest=com/filesacross/core/**/*Test,com/filesacross/transfers/**/*Test' \
      '-Dit.test=*IT' -Dsurefire.failIfNoSpecifiedTests=false
    ;;
  *)
    own=$(node scripts/java-part.mjs "${PART%/*}" "$parts") || exit 1
    set -- test -pl server -am "-Dtest=$own" -Dsurefire.failIfNoSpecifiedTests=false
    ;;
esac

result=0
./mvnw --batch-mode --no-transfer-progress --fail-at-end -Dmaven.test.failure.ignore=true "$@" 2>&1 |
  tee target/java.log
[ "${PIPESTATUS[0]}" -eq 0 ] || result=1
# Everything the servers of the tests logged is in there (Q-15).
scripts/check-logs.sh server/target/known-secrets.txt target/java.log || result=1
if [ -z "$own" ]; then
  # Here, because the commands of the upload test start the Java program that was just built.
  infra/upload-test/invented-files.sh && node --test infra/tests/invented-files.check.mjs || result=1
fi

# $1: module, $2: end of the names of the tests, $3: the plugin that runs them
expect_reports() {
  if [ -n "$(find "$1/src/test" -name "*$2.java")" ] &&
    ! ls "$1/target/$3-reports"/TEST-*"$2".xml >/dev/null 2>&1; then
    echo "No $3 tests ran in $1." >&2
    result=1
  fi
}
if [ -n "$own" ]; then
  for name in ${own//,/ }; do
    [ -s "server/target/surefire-reports/TEST-$name.xml" ] || { echo "$name didn't run." >&2; result=1; }
  done
else
  for tests in */src/test; do
    module=${tests%/src/test}
    # The other parts ran these.
    if [ -z "$PART" ] || [ "$module" != server ]; then expect_reports "$module" Test surefire; fi
    expect_reports "$module" IT failsafe
  done
fi
if grep -lE '<(failure|error|skipped)[ />]' ./*/target/*-reports/TEST-*.xml; then
  echo "Tests failed or were skipped in the reports named above." >&2
  result=1
fi
exit $result
