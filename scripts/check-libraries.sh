#!/usr/bin/env bash
# Checks every library, direct or not, for known security problems (Q-40). High and critical ones
# fail. First it proves that an old library with a known problem is noticed.
set -u
cd "$(dirname "$0")/.." || exit 1

mkdir -p target
work=$(mktemp -d "$PWD/target/libraries.XXXXXX") || exit 1
trap 'rm -rf "$work"' EXIT

# Ends with 3 when a problem blocks, so that a crash can't look like one.
# $1: name of the answer, then the options that name the lists
scan() {
  answer=$1
  shift
  docker compose --file scripts/scanners/compose.yaml run --rm -T --quiet-pull \
    --volume "$work:/lists:ro" osv-scanner scan source --format json "$@" >"$work/$answer"
  case $? in
    0 | 1) node scripts/known-problems.mjs "$work/$answer" ;;
    *) echo "The scanner could not finish." >&2; return 2 ;;
  esac
}

mkdir "$work/old"
cat >"$work/old/package-lock.json" <<'JSON'
{ "name": "old", "lockfileVersion": 3, "packages": {
  "node_modules/lodash": { "version": "4.17.4" } } }
JSON
scan old.json -L /lists/old/package-lock.json >/dev/null 2>&1
if [ $? -ne 3 ]; then
  echo "The scanner did not notice an old library, so its answer can't be trusted." >&2
  exit 1
fi

./mvnw --batch-mode --quiet org.cyclonedx:cyclonedx-maven-plugin:makeAggregateBom || exit 1
cp package-lock.json target/libraries.cdx.json "$work/" || exit 1
scan now.json -L /lists/package-lock.json -L /lists/libraries.cdx.json
