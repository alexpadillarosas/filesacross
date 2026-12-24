#!/usr/bin/env bash
# Prepares a throwaway server with infra/server/setup.sh, and tries the release command on it: real
# systemd, PostgreSQL, Caddy and our own package. Nothing in it can reach a network.
#   infra/tests/check-release.sh <built server>
set -u
cd "$(dirname "$0")/../.." || exit 1
. scripts/lib.sh

SERVER=${1:-server/target/quarkus-app}
IMAGE=filesacross-server-check
BOX="$IMAGE-$$"
work=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-release.XXXXXX") || exit 1
result=0

clean_up() {
  trap '' INT TERM
  trap - EXIT
  docker rm --force --volumes "$BOX" >/dev/null 2>&1
  rm -rf "$work"
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

box() { docker exec "$BOX" "$@"; }
install_release() { box filesacross-release "$@" >"$work/answer" 2>&1; }
passed() { say "ok      $1"; }
# Shows what the server said, and goes on, so that every failure is seen.
problem() { say "PROBLEM $1" "$(cat "$work/answer" 2>/dev/null)"; result=1; }
# $1: what is tried, $2: what the command must say, then the arguments of the release command
refuses() {
  local name=$1 words=$2
  shift 2
  if install_release "$@"; then problem "$name: it was accepted"
  elif ! grep -q -- "$words" "$work/answer"; then problem "$name: it did not say \"$words\""
  else passed "$name"; fi
}
accepts() {
  if install_release "$2"; then passed "$1"; else problem "$1: it was refused"; fi
}
current() { box readlink /opt/filesacross/current 2>/dev/null; }
status() {
  box curl -s --max-time 3 -H "Host: $1" "http://127.0.0.1:18080/api/$2/status"
}
# $1: what is tried, $2: the version that must be there
runs() {
  if [ "$(current)" = "releases/$2" ] &&
    [ "$(status app.filesacross.com staff)" = "{\"status\":\"running\",\"version\":\"$2\"}" ]; then
    passed "$1"
  else
    problem "$1: $(current) is installed, and the server says: $(status app.filesacross.com staff)"
  fi
}
check() {
  local name=$1
  shift
  if "$@" >"$work/answer" 2>&1; then passed "$name"; else problem "$name"; fi
}
check_not() {
  local name=$1
  shift
  if "$@" >"$work/answer" 2>&1; then problem "$name"; else passed "$name"; fi
}

version() { printf '1.0.%s-%040d' "$1" "$1"; }
A=$(version 1) B=$(version 2)
SILENT=$(version 3) CRASH=$(version 4) MIGRATION=$(version 5) PROXY=$(version 6) OTHER=$(version 7)

say "Building the packages and the server"
mkdir -p "$work/aws/releases" "$work/aws/parameters" "$work/broken"
scripts/package-release.sh "$A" "$SERVER" "$work/aws/releases" || fail "The package was not built."
javac -d "$work/broken" infra/tests/server/Broken.java &&
  jar --create --file "$work/broken/quarkus-run.jar" --main-class Broken -C "$work/broken" Broken.class ||
  fail "The broken server was not built."

# $1: version, $2: what is wrong with it, or nothing
variant() {
  local folder="$work/variant"
  rm -rf "$folder" && mkdir "$folder" && tar -xzf "$work/aws/releases/$A.tar.gz" -C "$folder" &&
    echo "$1" >"$folder/VERSION" || return 1
  case $2 in
    "") ;;
    proxy) printf '\nother.localhost {\n\tnot_a_setting\n}\n' >>"$folder/Caddyfile" ;;
    *)
      rm -rf "$folder/server" && mkdir "$folder/server" &&
        cp "$work/broken/quarkus-run.jar" "$folder/server/" && echo "$2" >"$folder/server/BROKEN"
      ;;
  esac && COPYFILE_DISABLE=1 tar --no-xattrs -czf "$work/aws/releases/$1.tar.gz" -C "$folder" .
}
variant "$B" "" && variant "$SILENT" silent && variant "$CRASH" crash &&
  variant "$MIGRATION" migration && variant "$PROXY" proxy || fail "The packages were not built."
# The name of one version, with another one inside.
cp "$work/aws/releases/$A.tar.gz" "$work/aws/releases/$OTHER.tar.gz"

app_password=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 40)
migration_password=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 40)
printf '%s\n' "$app_password" >"$work/aws/parameters/db-password"
printf '%s\n' "$migration_password" >"$work/aws/parameters/migration-db-password"
# QUARKUS_PROFILE is a mistake that must have no effect.
printf '%s\n' STAFF_HOST=app.filesacross.com VISITOR_HOST=secure.filesacross.com \
  RELEASES_BUCKET=invented AWS_REGION=ap-southeast-2 DATA_VOLUME_ID=vol-0 HEALTH_SECONDS=20 \
  QUARKUS_PROFILE=dev >"$work/settings"
chmod -R go+rX "$work"

docker build --quiet --tag "$IMAGE" --file infra/tests/server/Dockerfile infra >/dev/null ||
  fail "The throwaway server was not built."
# Systemd needs these rights. Its own network has no way out, so no certificate is asked for.
docker run --detach --name "$BOX" --privileged --cgroupns private --network none \
  --tmpfs /run --tmpfs /tmp --volume /data --volume "$work/aws:/aws:ro" "$IMAGE" >/dev/null ||
  fail "The throwaway server did not start."
wait_for_systemd() {
  local limit=$((SECONDS + 60))
  until box systemctl is-system-running 2>/dev/null | grep -qE 'running|degraded'; do
    [ "$SECONDS" -lt "$limit" ] || fail "systemd did not start."
    sleep 0.5
  done
}
wait_for_systemd

box mkdir -p /etc/filesacross
box sh -c 'cat >/etc/filesacross/settings' <"$work/settings" || true
docker cp --quiet "$work/settings" "$BOX:/etc/filesacross/settings"

say "" "Setting up"
check "setup.sh prepares the server" box /setup/setup.sh configure
check "setup.sh can run again" box /setup/setup.sh configure
check "the units have no mistakes" box systemd-analyze verify /etc/systemd/system/filesacross.service \
  /etc/systemd/system/filesacross-migrate@1.service /etc/systemd/system/caddy.service \
  /etc/systemd/system/filesacross-updates.timer
check "an empty disk is formatted" box sh -c 'truncate -s 400M /tmp/disk &&
  /setup/setup.sh format-if-empty /tmp/disk && blkid /tmp/disk | tee /tmp/first | grep xfs'
check "a disk with data is never formatted" box sh -c '/setup/setup.sh format-if-empty /tmp/disk &&
  blkid /tmp/disk | cmp - /tmp/first'
check_not "a disk that can't be read is not formatted" box /setup/setup.sh format-if-empty /tmp/none

say "" "Refused input"
before=$(box sh -c 'ls -A /opt/filesacross /opt/filesacross/releases')
for bad in "" " " "1.0.0" "1.0.0 $A" "$A; touch /tmp/taken" "$A;reboot" "../$A" "$A/.." \
  "\$(touch /tmp/taken)" "$A
$B" "--help" "1.0.1-$(printf '%040d' 1 | tr 0 A)"; do
  refuses "not a version: $(printf '%q' "$bad")" "this is not a version" "$bad"
done
refuses "two versions" "this is not a version" "$A" "$B"
refuses "no version" "this is not a version"
refuses "an unknown version" "is unknown" "$(version 99)"
refuses "a package of another version" "not the one of" "$OTHER"
if [ "$before" = "$(box sh -c 'ls -A /opt/filesacross /opt/filesacross/releases')" ] &&
  ! box test -e /tmp/taken; then
  passed "nothing changed"
else
  problem "something changed"
fi

say "" "First release"
refuses "the first release crashes" "nothing to return to" "$CRASH"
[ -z "$(current)" ] || problem "the crashed release is still installed"
accepts "a good release" "$A"
runs "it serves" "$A"

say "" "Next releases"
box filesacross-release "$SILENT" >"$work/first" 2>&1 &
first=$!
limit=$((SECONDS + 30))
until [ "$(current)" = "releases/$SILENT" ] || [ "$SECONDS" -ge "$limit" ]; do sleep 0.2; done
refuses "a second release at the same time" "another release" "$B"
if wait "$first"; then problem "a silent release was accepted"; else passed "a silent release fails"; fi
cp "$work/first" "$work/answer"
if grep -q "$SILENT.*$A is running again" "$work/first"; then
  passed "the message names both versions"
else
  problem "the message doesn't name both versions"
fi
runs "the previous release serves again by itself" "$A"
refuses "wrong settings for the web proxy" "refuses the settings" "$PROXY"
refuses "a failed database update" "Nothing was switched" "$MIGRATION"
runs "the running release was not touched" "$A"
accepts "the next good release, so the lock is free" "$B"
runs "it serves" "$B"
accepts "the same release again" "$B"

box sh -c 'echo $$ >/tmp/release.pid; exec filesacross-release "$1"' - "$SILENT" >"$work/answer" 2>&1 &
first=$!
limit=$((SECONDS + 30))
until [ "$(current)" = "releases/$SILENT" ] || [ "$SECONDS" -ge "$limit" ]; do sleep 0.2; done
box sh -c 'kill -TERM "$(cat /tmp/release.pid)"'
if wait "$first"; then problem "an interrupted release was accepted"
elif ! grep -q "was interrupted. Returning" "$work/answer"; then problem "it was not interrupted"; fi
runs "an interrupted release returns too" "$B"

say "" "The running server"
main_pid=$(box systemctl show --property MainPID --value filesacross.service)
environment=$(box sh -c "tr '\\0' '\\n' </proc/$main_pid/environ")
if grep -qx QUARKUS_PROFILE=prod <<<"$environment" && ! grep -q QUARKUS_PROFILE=dev <<<"$environment"; then
  passed "it uses the production profile, whatever the settings say"
else
  problem "it doesn't use the production profile"
fi
if grep -q "$app_password" <<<"$environment" && ! grep -q "$migration_password" <<<"$environment"; then
  passed "it has its own password and not the one for database changes"
else
  problem "it has the wrong passwords"
fi
check_not "its user can't read the passwords in Parameter Store's place" \
  box runuser -u filesacross -- ls /run/filesacross
check_not "the passwords are not in the settings of the services" sh -c \
  "docker exec '$BOX' systemctl show filesacross.service caddy.service | grep -E '$app_password|$migration_password'"
check_not "the passwords are on no disk and in no log" sh -c \
  "docker exec '$BOX' grep -rlE '$app_password|$migration_password' /etc /opt /var /data /root /home /usr/local /tmp"
check "the limits are in force" box sh -c '
  [ "$(systemctl show -p MemoryMax --value filesacross.service)" = 805306368 ] &&
  [ "$(systemctl show -p MemoryMax --value postgresql.service)" = 469762048 ] &&
  [ "$(systemctl show -p MemoryMax --value caddy.service)" = 201326592 ] &&
  systemctl show -p IPAddressDeny --value filesacross.service | grep -q "0.0.0.0/0" &&
  systemctl show -p IPAddressDeny --value caddy.service | grep -q "169.254.169.254"'
# Every listening port that isn't only for the server itself.
ports=$(box ss -Hltun | awk '{ print $5 }' | grep -vE '^(127\.|\[::1\]|\[::ffff:127\.)' | sed 's/.*://' | sort -un | xargs)
if [ "$ports" = "80 443" ]; then passed "only 80 and 443 are open"; else problem "open ports: $ports"; fi
folders=$(box ls -A /opt/filesacross/releases | xargs)
# The last two good ones, and the one that failed after them until the next good one.
if [ "$folders" = "$A $B $SILENT" ]; then
  passed "old releases are removed"
else
  problem "releases on the server: $folders"
fi

docker restart "$BOX" >/dev/null && wait_for_systemd
limit=$((SECONDS + 40))
until [ -n "$(status app.filesacross.com staff)" ] || [ "$SECONDS" -ge "$limit" ]; do sleep 0.5; done
box systemctl is-active postgresql.service caddy.service >/dev/null || problem "a service is off after a restart"
runs "after a restart the same release serves" "$B"

if [ "$result" -ne 0 ]; then
  say "" "Logs of the server:"
  box sh -c 'tail -n 25 /var/log/filesacross/server.log /var/log/filesacross/web.log
    journalctl --no-pager -n 40' 2>&1 | cut -c1-400
fi
exit $result
