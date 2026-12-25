#!/usr/bin/env bash
# Runs all Java tests, the test of the finished package and the coverage rule. A failing test does
# not stop the others (Q-33), so the reports decide at the end.
set -u
cd "$(dirname "$0")/.." || exit 1

# Results of an earlier run must not count.
rm -rf ./*/target/surefire-reports ./*/target/failsafe-reports ./*/target/jacoco-quarkus.exec \
  server/target/known-secrets.txt target/java.log
mkdir -p target

result=0
./mvnw --batch-mode --no-transfer-progress --fail-at-end -Dmaven.test.failure.ignore=true verify 2>&1 |
  tee target/java.log
[ "${PIPESTATUS[0]}" -eq 0 ] || result=1
# Everything the servers of the tests logged is in there (Q-15).
scripts/check-logs.sh server/target/known-secrets.txt target/java.log || result=1
# Here, because the commands of the upload test start the Java program that was just built.
infra/upload-test/invented-files.sh && node --test infra/tests/invented-files.check.mjs || result=1

# $1: module, $2: end of the names of the tests, $3: the plugin that runs them
expect_reports() {
  if [ -n "$(find "$1/src/test" -name "*$2.java")" ] &&
    ! ls "$1/target/$3-reports"/TEST-*"$2".xml >/dev/null 2>&1; then
    echo "No $3 tests ran in $1." >&2
    result=1
  fi
}
for tests in */src/test; do
  module=${tests%/src/test}
  expect_reports "$module" Test surefire
  expect_reports "$module" IT failsafe
done
if grep -lE '<(failure|error|skipped)[ />]' ./*/target/*-reports/TEST-*.xml; then
  echo "Tests failed or were skipped in the reports named above." >&2
  result=1
fi
exit $result
