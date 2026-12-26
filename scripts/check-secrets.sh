#!/usr/bin/env bash
# Looks for passwords and keys in the whole history and in the files as they are now (Q-39).
# First it proves that the scanner finds an invented key.
set -u -o pipefail
cd "$(dirname "$0")/.." || exit 1

if [ "$(git rev-parse --is-shallow-repository)" = true ]; then
  echo "Only part of the history is here, so it can't be checked." >&2
  exit 1
fi

scanner() { docker compose --file scripts/scanners/compose.yaml run --rm -T --quiet-pull "$@"; }

# Built from pieces, so that this file holds no key itself.
invented="AKIA""Q3Z7K5XWN2RTVB6M"
printf 'key = "%s"\n' "$invented" |
  scanner --volume "$PWD:/repo:ro" gitleaks stdin --config /repo/.gitleaks.toml --no-banner --redact --log-level error --exit-code 42 >/dev/null
if [ $? -ne 42 ]; then
  echo "The scanner did not find an invented key, so its answer can't be trusted." >&2
  exit 1
fi

result=0
scanner --volume "$PWD:/repo:ro" gitleaks git /repo --config /repo/.gitleaks.toml \
  --no-banner --redact --verbose || result=1
git ls-files --cached --others --exclude-standard -z |
  while IFS= read -r -d '' file; do
    # Not the ones that are deleted but not committed yet.
    if [ -f "$file" ]; then printf '%s\0' "$file"; fi
  done |
  tar --null -T - -cf - |
  scanner --entrypoint sh gitleaks -c 'mkdir /tmp/files && tar -xf - -C /tmp/files &&
    gitleaks dir /tmp/files --config /tmp/files/.gitleaks.toml --no-banner --redact --verbose' ||
  result=1
exit $result
