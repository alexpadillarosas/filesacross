#!/usr/bin/env bash
# Checks the CloudFormation files and every shell script with fixed versions of cfn-lint and
# ShellCheck. Neither can reach a network, and nothing is sent to AWS.
set -u
cd "$(dirname "$0")/.." || exit 1

result=0
docker build --quiet --tag filesacross-cfn-lint infra/tests/cfn-lint >/dev/null || exit 1
# "I" adds the advice to the errors and warnings.
docker run --rm --network none --volume "$PWD/infra:/infra:ro" filesacross-cfn-lint \
  --regions ap-southeast-2 --include-checks I -- \
  /infra/budget.yaml /infra/backup.yaml /infra/evidence.yaml /infra/changes.yaml /infra/records.yaml \
  /infra/server.yaml /infra/github-release.yaml /infra/email.yaml /infra/upload-test.yaml || result=1
# The certificate of the website can only be there.
docker run --rm --network none --volume "$PWD/infra:/infra:ro" filesacross-cfn-lint \
  --regions us-east-1 --include-checks I -- /infra/website.yaml || result=1

scripts=()
while IFS= read -r file; do
  if [ -f "$file" ] && head -n 1 "$file" | grep -qE '^#!.*\b(ba)?sh$'; then scripts+=("$file"); fi
done < <(git ls-files --cached --others --exclude-standard -- '*.sh' infra)
# Left out: functions that only a trap calls, and "A && B || C", which the scripts use on purpose.
docker compose --file infra/tests/compose.yaml run --rm -T --quiet-pull --volume "$PWD:/mnt:ro" \
  --workdir /mnt shellcheck --exclude=SC2015,SC2329 --external-sources --source-path=SCRIPTDIR/.. "${scripts[@]}" || result=1
exit $result
