#!/usr/bin/env bash
# Runs all Java tests, the test of the finished package and the coverage rule. A failing test does
# not stop the others (Q-33), so the reports decide at the end.
set -u
cd "$(dirname "$0")/.." || exit 1

# Results of an earlier run must not count.
rm -rf ./*/target/surefire-reports ./*/target/failsafe-reports ./*/target/jacoco-quarkus.exec

result=0
./mvnw --batch-mode --no-transfer-progress --fail-at-end -Dmaven.test.failure.ignore=true verify ||
  result=1

for kind in surefire failsafe; do
  if ! ls server/target/$kind-reports/TEST-*.xml >/dev/null 2>&1; then
    echo "No $kind tests ran in the server." >&2
    result=1
  fi
done
if grep -lE '<(failure|error|skipped)[ />]' ./*/target/*-reports/TEST-*.xml; then
  echo "Tests failed or were skipped in the reports named above." >&2
  result=1
fi
exit $result
