#!/usr/bin/env bash
# Measures by hand how much memory and time it takes to read the largest accepted PDF and ZIP. It
# makes about 2 GB of invented files in a folder of its own, and deletes them at the end. Each file is
# read in a container that has as much memory as given here, no swap and no network.
#   infra/upload-test/measure-reading.sh [megabytes for the process, and of them for Java's objects]
# The time is the one of this computer. The server has another processor and disk.
set -u
cd "$(dirname "$0")/../.." || exit 1
. scripts/lib.sh

need_java
need_docker
LIMIT=${1:-320} HEAP=${2:-192}
# The Java of the server, already used by the tests.
IMAGE=amazoncorretto:25-al2023-headless
docker image inspect "$IMAGE" >/dev/null 2>&1 || fail "The image $IMAGE is missing. Nothing is downloaded here."
infra/upload-test/invented-files.sh || exit 1
mkdir -p target
work=$(mktemp -d "$PWD/target/reading.XXXXXX") || exit 1
NAME=filesacross-reading-$$
clean_up() {
  trap - EXIT
  docker rm --force "$NAME" >/dev/null 2>&1
  rm -rf "$work"
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mkdir "$work/libraries" "$work/files" "$work/unpacked"
tr ':' '\n' <transfers/target/invented-files.classpath | grep '\.jar$' |
  while IFS= read -r library; do cp "$library" "$work/libraries/"; done
package=com.filesacross.transfers.files
java -cp "transfers/target/test-classes:transfers/target/classes:$work/libraries/*" "$package.BigFiles" "$work/files" || exit 1

say "" "At most $LIMIT MB for the process, $HEAP MB of them for Java's objects:"
for file in "$work"/files/*; do
  printf '%s: ' "$(basename "$file")"
  docker run --name "$NAME" --network none --memory "${LIMIT}m" --memory-swap "${LIMIT}m" --cpus 2 \
    --volume "$PWD/transfers/target/test-classes:/classes:ro" --volume "$PWD/transfers/target/classes:/main:ro" \
    --volume "$work:/work" "$IMAGE" \
    timeout 300 java "-Xmx${HEAP}m" -XX:MaxMetaspaceSize=64m -XX:ReservedCodeCacheSize=32m \
    -XX:MaxDirectMemorySize=16m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -XX:-CreateCoredumpOnCrash \
    -Djava.awt.headless=true -cp '/classes:/main:/work/libraries/*' "$package.TrialReading" \
    "/work/files/$(basename "$file")" /work/unpacked >"$work/answer" 2>&1
  ended=$?
  killed=$(docker inspect --format '{{.State.OOMKilled}}' "$NAME")
  docker rm "$NAME" >/dev/null
  rm -f "$work"/unpacked/*
  if [ "$ended" -eq 0 ]; then
    tail -n 1 "$work/answer"
  elif [ "$killed" = true ]; then
    say "stopped by the system, because the process needed more"
  elif [ "$ended" -eq 124 ]; then
    say "stopped after 5 minutes, the limit of the plan"
  elif grep -q OutOfMemoryError "$work/answer"; then
    say "stopped by Java, because its objects needed more"
  else
    say "failed: $(tail -n 1 "$work/answer")"
  fi
done
