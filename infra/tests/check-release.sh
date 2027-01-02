#!/usr/bin/env bash
# Prepares a throwaway server with infra/server/setup.sh, and tries the release command on it: real
# systemd, PostgreSQL, Caddy and our own package. Nothing in it can reach a network.
#   infra/tests/check-release.sh <built server>
set -u
cd "$(dirname "$0")/../.." || exit 1
. scripts/lib.sh
. infra/tests/server/lib.sh

SERVER=${1:-server/target/quarkus-app}
NAME="filesacross-server-check-$$"
work=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-release.XXXXXX") || exit 1
result=0

clean_up() {
  trap '' INT TERM
  trap - EXIT
  # shellcheck disable=SC2046
  kill $(jobs -p) 2>/dev/null
  docker rm --force --volumes "$NAME-1" "$NAME-2" "$NAME-3" "$NAME-4" >/dev/null 2>&1
  rm -rf "$work"
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# $1: what is tried, $2: what the command must say, then its arguments
refuses_input() {
  local name=$1 words=$2
  shift 2
  if box filesacross-release "$@" >"$answer" 2>&1; then problem "$name: it was accepted"
  else says "$name" "$words"; fi
}
# $1: what is tried, $2: what the command must say, $3: version
refuses() {
  if install_release "$3"; then problem "$1: it was accepted"; else says "$1" "$2"; fi
}
accepts() { check "$1" install_release "$2"; }
# The mark of a release in the settings that Caddy uses at this moment.
proxy_uses() {
  box curl -s --unix-socket /run/caddy/admin.sock http://localhost/config/ | grep -q "settings-of-$1"
}
# $1: what is tried, $2: the version that must be there, in every part
runs() {
  if [ "$(current)" = "releases/$2" ] && [ "$(version_of app.filesacross.com staff)" = "$2" ] &&
    [ "$(version_of secure.filesacross.com visitor)" = "$2" ] && proxy_uses "$2" &&
    ! box test -e /opt/filesacross/unconfirmed; then
    passed "$1"
  else
    problem "$1: $(current) is installed, and the server says: $(version_of app.filesacross.com staff)"
  fi
}
# $1: seconds for a new release, $2: seconds for a return
limits() {
  box sed -i "s/^HEALTH_SECONDS=.*/HEALTH_SECONDS=$1/; s/^RETURN_SECONDS=.*/RETURN_SECONDS=$2/" \
    /etc/filesacross/settings
}
answers_with() { [ "$(version_of app.filesacross.com staff)" = "$1" ]; }
is_current() { [ "$(current)" = "releases/$1" ]; }
# So that none of ours fires by itself in the middle of a check, whatever time it is. One of them holds the lock of the
# releases then. Only after the check that they are planned. Disabled ones stay so after a restart, too.
stop_timers() {
  box systemctl disable --now filesacross-dispose.timer filesacross-backup.timer filesacross-updates.timer \
    >"$answer" 2>&1 || problem "the timers can't be stopped"
  # One that fired before that.
  box systemctl stop filesacross-dispose.service filesacross-backup.service filesacross-updates.service
}
# $@: names of variables with secrets, with | between several. Puts all of them into "known", to look for them. An empty
# one would be in every line, and look as if all of them were there.
all_known() {
  local name value
  known=""
  for name; do
    value=${!name}
    value=${value#|}
    case "|$value|" in
      *"||"*)
        : >"$answer"
        problem "nothing to look for: $name is empty, or a part of it"
        return 1
        ;;
    esac
    known="$known${known:+|}$value"
  done
}
# Starts a release in its own process group, and waits until it has switched.
start_release() {
  box setsid --wait sh -c 'echo $$ >/tmp/release.pid; exec filesacross-release "$@"' - \
    "$1" "$(sum_of "$1")" >"$first_answer" 2>&1 &
  first=$!
  wait_until is_current "$1" || problem "$1 was never switched to"
}
signal_group() { box sh -c 'kill "-$1" -- "-$(cat /tmp/release.pid)"' - "$1"; }

version() { printf '1.0.%s-%040d' "$1" "$1"; }
CRASH=$(version 1) A=$(version 2) SILENT=$(version 3) MIGRATION=$(version 4) PROXY=$(version 5)
OTHER=$(version 6) WRONG=$(version 7) STAFF=$(version 8) B=$(version 9) C=$(version 10)
OLDER=$(version 0)
# Used after B and after C, because the server refuses what is older.
SILENT_B=$(version 11) MIGRATION_C=$(version 12) SILENT_C=$(version 13)

say "Building the packages and the server"
mkdir -p "$work/aws/releases" "$work/aws/parameters" "$work/broken" "$work/package"
scripts/package-release.sh "$A" "$SERVER" "$work/first-package" || fail "The package was not built."
scripts/package-release.sh "$A" "$SERVER" "$work/second-package" || fail "The package was not built."
javac -d "$work/broken" infra/tests/server/Broken.java &&
  jar --create --file "$work/broken/quarkus-run.jar" --main-class Broken -C "$work/broken" Broken.class ||
  fail "The broken server was not built."
tar -xzf "$work/first-package/$A.tar.gz" -C "$work/package" || fail "The package can't be unpacked."

# $1: version, $2: what is wrong with it, or nothing
variant() {
  local folder="$work/variant-$1"
  cp -R "$work/package" "$folder" && echo "$1" >"$folder/VERSION" || return 1
  # Each release has its own mark in the settings of Caddy and in its pages.
  printf '\nhttp://settings-of-%s.localhost {\n\trespond 404\n}\n' "$1" >>"$folder/Caddyfile"
  for app in staff-app secure-app; do echo "<!-- $1 -->" >>"$folder/$app/index.html"; done
  case $2 in
    "") ;;
    proxy) printf '\nother.localhost {\n\tnot_a_setting\n}\n' >>"$folder/Caddyfile" ;;
    *)
      rm -rf "$folder/server" && mkdir "$folder/server" &&
        cp "$work/broken/quarkus-run.jar" "$folder/server/" && echo "$2" >"$folder/server/BROKEN"
      ;;
  esac && COPYFILE_DISABLE=1 tar --no-xattrs -czf "$work/aws/releases/$1.tar.gz" -C "$folder" .
}
builds=""
while read -r one how; do
  variant "$one" "$how" &
  builds="$builds $!"
done <<END
$A
$B
$C
$OLDER
$SILENT silent
$SILENT_B silent
$SILENT_C silent
$CRASH crash
$MIGRATION migration
$MIGRATION_C migration
$WRONG wrong-version
$STAFF staff-only
$PROXY proxy
END
for build in $builds; do wait "$build" || fail "The packages were not built."; done
# The name of one version, with another one inside.
cp "$work/aws/releases/$A.tar.gz" "$work/aws/releases/$OTHER.tar.gz"

SUM=$(sum_of "$A")

app_password=$(random) migration_password=$(random) disposal_password=$(random)
new_app_password=$(random) new_migration_password=$(random) new_disposal_password=$(random)
link_key=$(random 43) new_link_key=$(random 43)
# QUARKUS_PROFILE is a mistake that must have no effect.
printf '%s\n' STAFF_HOST=app.filesacross.com VISITOR_HOST=secure.filesacross.com \
  RELEASES_BUCKET=invented AWS_REGION=ap-southeast-2 HEALTH_SECONDS=60 RETURN_SECONDS=60 \
  AUTHENTICATOR_KEY=invented-key SENDING_ADDRESS=no-reply@filesacross.com EMAIL_REPORTS=invented-queue \
  EVIDENCE_BUCKET=invented-evidence CHANGES_BUCKET=invented-changes LINK_KEY_VERSION=1 QUARKUS_PROFILE=dev \
  UPLOADS= INCOMING_ADDRESS=http://127.0.0.1:4566/invented-incoming \
  EVIDENCE_ADDRESS=http://127.0.0.1:4566/invented-evidence \
  RECORDS_ADDRESS=http://127.0.0.1:4566/invented-records \
  LOCKED_ADDRESS=http://127.0.0.1:4566/invented-locked SCAN_RESULTS=invented-scans >"$work/settings"
# Certificates that only the throwaway server trusts.
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 300 \
  -subj /CN=invented -addext 'subjectAltName=DNS:app.filesacross.com,DNS:secure.filesacross.com' \
  -keyout "$work/aws/site.key" -out "$work/aws/site.crt" 2>/dev/null || fail "No certificate was made."
chmod -R go+rX "$work"

build_server_image

# Whoever can read it can hold it, and nothing could be released or restored meanwhile.
lock_is_closed() {
  box sh -c 'lock=/run/filesacross-release.lock
    [ "$(stat -c "%F %a %U %G" $lock)" = "regular empty file 640 root filesacross-dispose" ] &&
      runuser -u filesacross-dispose -- flock --nonblock $lock true || exit 1
    for user in filesacross filesacross-migrate caddy postgres nobody; do
      ! runuser -u "$user" -- flock --nonblock $lock true 2>/dev/null || exit 1
    done'
}

part_1() {
  answer="$work/answer"
  say "" "The package"
  for app in staff-app secure-app; do
    check "it holds exactly the finished pages of $app" diff -r "$app/dist" "$work/package/$app"
  done
  check "the same content gives the same package" \
    cmp "$work/first-package/$A.tar.gz" "$work/second-package/$A.tar.gz"

  say "" "Setting up"
  start_server 1
  box sed -i "/filesacross\/postgresql.conf/d" /data/postgresql/postgresql.conf
  check "setup.sh can run again, after it was cut off" box /setup/setup.sh configure
  stop_timers
  check "the database reads our settings, once" box sh -c \
    '[ "$(grep -c filesacross/postgresql.conf /data/postgresql/postgresql.conf)" = 1 ]'
  check "the units have no mistakes" box systemd-analyze verify /etc/systemd/system/filesacross.service \
    /etc/systemd/system/filesacross-migrate@1.service /etc/systemd/system/caddy.service \
    /etc/systemd/system/filesacross-secret@server.service \
    /etc/systemd/system/filesacross-return.service /etc/systemd/system/filesacross-updates.timer \
    /etc/systemd/system/filesacross-dispose.timer /etc/systemd/system/filesacross-dispose.service \
    /etc/systemd/system/filesacross-kms.socket /etc/systemd/system/filesacross-kms@1.service \
    /etc/systemd/system/filesacross-email.socket /etc/systemd/system/filesacross-email@1.service \
    /etc/systemd/system/filesacross-files.socket /etc/systemd/system/filesacross-files@1.service \
    /etc/systemd/system/filesacross-uploads.socket /etc/systemd/system/filesacross-uploads@1.service \
    /etc/systemd/system/filesacross-records.socket /etc/systemd/system/filesacross-records@1.service \
    /etc/systemd/system/filesacross-downloads.socket /etc/systemd/system/filesacross-downloads@1.service \
    /etc/systemd/system/filesacross-papers.socket /etc/systemd/system/filesacross-papers@1.service \
    /etc/systemd/system/filesacross-scans.socket /etc/systemd/system/filesacross-scans@1.service \
    /etc/systemd/system/filesacross-fetch.socket /etc/systemd/system/filesacross-fetch@1.service \
    /etc/systemd/system/filesacross-check.socket /etc/systemd/system/filesacross-check@1.service \
    /etc/systemd/system/filesacross-log.socket /etc/systemd/system/filesacross-log@1.service
  check "only root and the deletion can hold the lock of the releases" lock_is_closed
  check "the size of the logs is looked at every hour" box sh -c \
    'systemctl show -p TimersCalendar logrotate.timer | grep -F "OnCalendar=*-*-* *:00:00" &&
      ! systemctl show -p TimersCalendar logrotate.timer | grep -F "OnCalendar=*-*-* 00:00:00"'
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
    refuses_input "not a version: $(printf '%q' "$bad")" "this is not a version" "$bad" "$SUM"
  done
  refuses_input "no version" "this is not a version"
  refuses_input "too many values" "this is not a version" "$A" "$SUM" "$SUM"
  refuses_input "two versions" "this is not a SHA-256" "$A" "$B"
  refuses_input "a checksum with a command" "this is not a SHA-256" "$A" "$SUM;touch /tmp/taken"
  refuses_input "a new version without its checksum" "SHA-256 of .* is needed" "$A"
  refuses_input "an unknown version" "is unknown" "$(version 99)" "$SUM"
  refuses_input "a package that isn't the approved one" "not the approved one" "$B" "$SUM"
  refuses "a package of another version" "not the one of" "$OTHER"
  if [ "$before" = "$(box sh -c 'ls -A /opt/filesacross /opt/filesacross/releases')" ] &&
    ! box test -e /tmp/taken; then
    passed "nothing changed"
  else
    problem "something changed"
  fi

  say "" "First release"
  limits 6 60
  refuses "the first release crashes" "nothing to return to" "$CRASH"
  [ -z "$(current)" ] || problem "the crashed release is still installed"
  limits 60 60
  accepts "a good release, before there is a certificate" "$A"
  runs "it serves" "$A"
  log=/var/log/filesacross/server.log
  check "it can use the fonts of the PDFs" \
    wait_until box grep -q "The fonts of the PDFs can be used" "$log"
  box sh -c 'mkdir /root/away && mv /usr/lib64/libfontconfig.so.* /root/away && systemctl restart filesacross'
  check "without fontconfig it starts, too" wait_until answers_with "$A"
  check "and its log says what is missing" \
    wait_until box grep -q "ERROR.*The fonts of the PDFs can't be used. Is fontconfig installed?" "$log"
  box sh -c 'mv /root/away/* /usr/lib64/ && systemctl restart filesacross'
  wait_until answers_with "$A" || problem "it doesn't serve again with fontconfig"
  check "no password is left in /run" box sh -c '[ -d /run/filesacross ] && [ -z "$(ls -A /run/filesacross)" ]'

  add_certificates
  check "the same release again, now over HTTPS" install_release "$A"
  check "HTTPS really answers" box curl -sf --resolve app.filesacross.com:443:127.0.0.1 \
    https://app.filesacross.com/

  say "" "Releases that must not stay"
  limits 8 60
  box mkdir /opt/filesacross/releases/.new.left
  start_release "$SILENT"
  check "Caddy's settings follow the switch" wait_until proxy_uses "$SILENT"
  refuses "a second release at the same time" "another release" "$B"
  if wait "$first"; then problem "a silent release was accepted"; else passed "a silent release fails"; fi
  cp "$first_answer" "$answer"
  says "the message names both versions" "$SILENT.*$A is running again"
  runs "the previous release serves again by itself, also in Caddy" "$A"
  check_not "what an earlier release left is removed" box test -e /opt/filesacross/releases/.new.left
  refuses "one that answers with another version" "did not pass its health check" "$WRONG"
  refuses "one that answers only on the staff site" "did not pass its health check" "$STAFF"
  refuses "wrong settings for the web proxy" "refuses the settings" "$PROXY"
  refuses "a failed database update" "Nothing was switched" "$MIGRATION"
  runs "the previous release still serves" "$A"

  show_logs
}

part_2() {
  say "" "Interrupted and broken"
  start_server 2
  stop_timers
  accepts "a good release" "$A"
  add_certificates
  limits 8 60
  for signal in TERM HUP; do
    start_release "$SILENT"
    signal_group "$signal"
    if wait "$first"; then problem "an interrupted release was accepted"; fi
    box tail -n 4 /var/log/filesacross/release.log >"$answer"
    says "$signal for everything at once is noticed" "was interrupted. Returning"
    runs "$signal for everything at once returns too" "$A"
  done

  start_release "$SILENT"
  signal_group KILL
  wait "$first"
  limits 60 60
  accepts "the next release after one that was killed" "$B"
  says "it returned first" "cut off before its health check"
  runs "it serves" "$B"

  limits 6 6
  box sh -c 'mkdir -p /run/systemd/system/caddy.service.d &&
    printf "[Service]\nExecStartPre=/bin/false\n" >/run/systemd/system/caddy.service.d/off.conf &&
    systemctl daemon-reload && systemctl stop caddy'
  refuses "any release while Caddy is down" "doesn't answer either. A person must look" "$C"
  box sh -c 'rm -r /run/systemd/system/caddy.service.d && systemctl daemon-reload &&
    systemctl start caddy && systemctl stop filesacross && mv /opt/filesacross/current/server /tmp/server'
  refuses "a bad release when the previous one is broken too" "doesn't answer either. A person must look" \
    "$SILENT_B"
  box sh -c 'mv /tmp/server /opt/filesacross/current/server && systemctl restart filesacross'
  limits 60 60
  accepts "a repaired release" "$B"
  runs "it serves" "$B"

  show_logs
}

part_3() {
  start_server 3
  check "the daily deletion is planned for every night, before the backup" box sh -c \
    '[ "$(systemctl is-enabled filesacross-dispose.timer) $(systemctl is-active filesacross-dispose.timer)" = "enabled active" ] &&
      systemctl show -p TimersCalendar filesacross-dispose.timer | grep -F "OnCalendar=*-*-* 01:00:00 Australia/Sydney" &&
      systemctl show -p After --value filesacross-backup.service | grep -w filesacross-dispose.service'
  stop_timers

  say "" "Older releases"
  accepts "the first release" "$A"
  add_certificates
  accepts "the second" "$B"
  accepts "a newer release" "$C"
  accepts "back to the one before" "$B"
  refuses "one from before that" "is too old" "$A"
  refuses "an older one that was never here" "is too old" "$OLDER"
  refuses_input "another package of a known version" "not the package of" "$C" "$SUM"
  check "an older one on purpose, with the checksum that the server remembers" \
    box filesacross-release --older "$A"
  check "and to the newest again" box filesacross-release "$C"
  runs "it serves" "$C"
  folders=$(box ls -A /opt/filesacross/releases | sort | xargs)
  if [ "$folders" = "$(printf '%s\n' "$A" "$C" | sort | xargs)" ]; then
    passed "only the last two stay on the server"
  else
    problem "releases on the server: $folders"
  fi

  say "" "Replaced passwords"
  signs_in() {
    box env PGPASSWORD="$2" psql -h 127.0.0.1 -U "$1" -d filesacross -XAtc 'SELECT 1'
}
printf '%s\n' "$new_app_password" >"$parameters/db-password"
box systemctl restart filesacross
wait_until signs_in filesacross_app "$new_app_password" >/dev/null 2>&1
check "a restart alone is enough" signs_in filesacross_app "$new_app_password"
printf '%s\n' "$app_password" >"$parameters/db-password"
refuses "a failed database update after a replacement" "Nothing was switched" "$MIGRATION_C"
runs "the running release has the new password" "$C"
refuses "the release before, now that later changes may have run" "is too old" "$B"
printf '%s\n' "$new_app_password" >"$parameters/db-password"
printf '%s\n' "$new_migration_password" >"$parameters/migration-db-password"
printf '%s\n' "$new_disposal_password" >"$parameters/disposal-db-password"
accepts "the same release takes all" "$C"
check "the new one works" signs_in filesacross_app "$new_app_password"
check "also for database changes" signs_in filesacross_migrator "$new_migration_password"
check "and for the deletion" signs_in filesacross_disposal "$new_disposal_password"
check_not "the old one doesn't" signs_in filesacross_app "$app_password"
check_not "also for database changes" signs_in filesacross_migrator "$migration_password"
check_not "and for the deletion" signs_in filesacross_disposal "$disposal_password"

say "" "The running server"
main_pid=$(box systemctl show --property MainPID --value filesacross.service)
environment=$(box sh -c "tr '\\0' '\\n' </proc/$main_pid/environ")
if grep -qx QUARKUS_PROFILE=prod <<<"$environment" && ! grep -q QUARKUS_PROFILE=dev <<<"$environment"; then
  passed "it uses the production profile, whatever the settings say"
else
  problem "it doesn't use the production profile"
fi
if grep -q "$new_app_password" <<<"$environment" && ! grep -qE "$new_migration_password|$new_disposal_password" <<<"$environment"; then
  passed "it has its own password, and not the ones for database changes and for the deletion"
else
  problem "it has the wrong passwords"
fi

say "" "The key of the links"
# The lines of the running server that begin like this.
link_keys() {
  box sh -c "tr '\\0' '\\n' </proc/$(box systemctl show --property MainPID --value filesacross.service)/environ" |
    grep ^FILESACROSS_LINK_KEY | sort
}
serves() { [ -n "$(version_of app.filesacross.com staff)" ]; }
first_key="FILESACROSS_LINK_KEY=$link_key
FILESACROSS_LINK_KEY_VERSION=1"
check "the server has it with its number" test "$(link_keys)" = "$first_key"
number_is() { box sed -i "s/^LINK_KEY_VERSION=.*/LINK_KEY_VERSION=$1/" /etc/filesacross/settings; }
number_is 2
check_not "without the next key, the settings can't name it" \
  box /usr/local/lib/filesacross/secret for server
says "and it says which parameter is missing" "The parameter link-key-2 can't be read"
printf '%s\n' "${new_link_key%?}" >"$parameters/link-key-2"
check_not "one that is too short is refused" box /usr/local/lib/filesacross/secret for server
says "and it says why" "link-key-2 must be 43 to 128 letters and digits"
number_is nothing
check_not "so is a number that is none" box /usr/local/lib/filesacross/secret for server
printf '%s\n' "$new_link_key" >"$parameters/link-key-2"
number_is 2
box systemctl restart filesacross
check "with it, the server runs again" wait_until serves
check "and has both, because emails with the one before may still wait" test "$(link_keys)" = \
  "FILESACROSS_LINK_KEY=$new_link_key
FILESACROSS_LINK_KEY_BEFORE=$link_key
FILESACROSS_LINK_KEY_VERSION=2"
touch "$parameters/link-key-1.refused"
check_not "when AWS doesn't give the one before, nobody guesses that it was deleted" \
  box /usr/local/lib/filesacross/secret for server
says "and it says which one" "The parameter link-key-1 can't be read"
rm "$parameters/link-key-1.refused"
printf '%s\n' "${link_key%?}" >"$parameters/link-key-1"
check_not "nor is one before that is too short left out" box /usr/local/lib/filesacross/secret for server
rm "$parameters/link-key-1"
check "but it can be deleted" box /usr/local/lib/filesacross/secret for server
says "with a warning" "WARNING: there is no link-key-1"
says "and with what AWS said" "(ParameterNotFound)"
check_not "of which no file stays" box test -e /run/filesacross/complaints
box systemctl restart filesacross
check "and the server runs with the newest one" wait_until serves
check "and has only that" test "$(link_keys)" = "FILESACROSS_LINK_KEY=$new_link_key
FILESACROSS_LINK_KEY_VERSION=2"
printf '%s\n' "$link_key" >"$parameters/link-key-1"

say "" "The daily deletion of what was never signed"
check "it waits until an interrupted release is taken back" box sh -c \
  'systemctl show -p After --value filesacross-dispose.service | grep -w filesacross-return.service'
deletions() { box grep -c "^Deleted unsigned requests: 0\." /var/log/filesacross/release.log; }
check "it runs with its own role, and finds nothing to delete" box systemctl start filesacross-dispose
[ "$(deletions)" = 1 ] || problem "it didn't say what it did"
check_not "its password is gone afterwards" box test -e /run/filesacross/dispose
check_not "not during a release or a restore" box flock /run/filesacross-release.lock systemctl start filesacross-dispose
check "and it says why" box grep -q "nothing was deleted, because a release" /var/log/filesacross/release.log
mv "$parameters/disposal-db-password" "$work/disposal-db-password"
check_not "not without its password" box systemctl start filesacross-dispose
check_not "nor are the roles changed" box /usr/local/lib/filesacross/secret roles /opt/filesacross/current
says "and it names the parameter that is missing" "The parameter disposal-db-password can't be read"
mv "$work/disposal-db-password" "$parameters/disposal-db-password"
check "with it, it runs again" box systemctl start filesacross-dispose
check "after releases and deletions, the lock is as before" lock_is_closed
box touch /data/filesacross/restored
box systemctl start filesacross-dispose
[ "$(deletions)" = 2 ] && passed "it leaves a restored database alone" || problem "it ran in a restored database"
box rm /data/filesacross/restored
check_not "its user can't read the folder of the passwords" \
  box runuser -u filesacross -- ls /run/filesacross
if all_known app_password migration_password new_app_password new_migration_password disposal_password \
  new_disposal_password link_key new_link_key; then
  check_not "the passwords are not in the settings of the services" sh -c \
    "docker exec '$BOX' systemctl show filesacross.service caddy.service filesacross-secret@server.service filesacross-dispose.service | grep -E '$known'"
  check_not "the passwords are on no disk and in no log" sh -c \
    "docker exec '$BOX' sh -c \"journalctl --no-pager | grep -E '$known' ||
      grep -rlE '$known' /etc /opt /var /data /root /home /usr/local /tmp\""
fi

# From inside the group of a service, where its network rules hold for every program.
asks_from() {
  box sh -c 'echo $$ >"/sys/fs/cgroup/system.slice/$1/cgroup.procs" &&
    exec curl -s --max-time 2 "$2"' - "$1" "$2"
}
AWS_ACCESS=http://169.254.169.254:8000/
check "the server itself reaches the address of its AWS access" box curl -sf --max-time 2 "$AWS_ACCESS"
for service in filesacross.service caddy.service postgresql.service; do
  check "$service reaches the server's own programs" asks_from "$service" http://127.0.0.1:18080/
  check_not "but not that address" asks_from "$service" "$AWS_ACCESS"
done
check "the limits are in force" box sh -c '
  [ "$(systemctl show -p MemoryMax --value filesacross.service)" = 805306368 ] &&
  [ "$(systemctl show -p MemoryMax --value postgresql.service)" = 469762048 ] &&
  [ "$(systemctl show -p MemoryMax --value caddy.service)" = 201326592 ]'
box runuser -u postgres -- psql -d filesacross -c "SELECT 'invented-patient'::date" >/dev/null 2>&1
check_not "the database's log doesn't repeat a failing statement" sh -c \
  "docker exec '$BOX' journalctl --no-pager | grep invented-patient"
# Every listening port that isn't only for the server itself, or the stand-in for AWS.
ports=$(box ss -Hltun | awk '{ print $5 }' | grep -vE '^(127\.|\[::1\]|\[::ffff:127\.|169\.254\.)' | sed 's/.*://' | sort -un | xargs)
if [ "$ports" = "80 443" ]; then passed "only 80 and 443 are open"; else problem "open ports: $ports"; fi

say "" "The weekly update"
# $1: what dnf does. The other commands are stand-ins too, so nothing restarts.
update() {
  box sh -c 'mkdir -p /root/fake && cd /root/fake && rm -f restarted packages && echo old >packages
    printf "#!/bin/sh\ncat /root/fake/packages\n" >rpm
    printf "#!/bin/sh\n%s\n" "$1" >dnf
    printf "#!/bin/sh\nflock --nonblock /run/filesacross-release.lock true || touch /root/fake/restarted\n" >systemctl
    chmod +x rpm dnf systemctl
    PATH=/root/fake:$PATH REBOOT_SECONDS=0 /usr/local/lib/filesacross/weekly-updates' - "$1"
}
check "without updates it works" update true
check_not "and nothing restarts" box test -e /root/fake/restarted
check "with updates it works" update 'echo new >/root/fake/packages'
check "and the server restarts, while no release can start" box test -e /root/fake/restarted
check_not "an error is reported" update 'echo half >/root/fake/packages; exit 1'
check "but the server restarts for what was replaced" box test -e /root/fake/restarted

say "" "Restarts"
docker restart "$BOX" >/dev/null && wait_until systemd_runs && wait_until answers_with "$C"
wait_until proxy_uses "$C"
runs "after a restart the same release serves" "$C"
check "after a restart, the lock is there again, and as before" lock_is_closed
start_release "$SILENT_C"
docker kill "$BOX" >/dev/null
wait "$first"
docker start "$BOX" >/dev/null && wait_until systemd_runs && wait_until answers_with "$C"
wait_until proxy_uses "$C"
runs "after a power failure during a release the previous one serves" "$C"

show_logs
}

part_4() {
  say "" "The Super Admin"
  start_server 4
  stop_timers
  check_not "there is no account without a release" box filesacross-account
  says "and it says why" "no release is installed"
  accepts "a good release" "$A"

  local email=robin@clinic.example password="an invented password" link key code session
  local tokens="" recovery=""
  # $1: method, $2: the part after /api/staff/, $3: what is sent, then other options of curl
  asks() {
    local method=$1 path=$2 content=$3
    shift 3
    docker exec -i "$BOX" curl -s -w '\n%{http_code}\n' -X "$method" "$@" -H 'Host: app.filesacross.com' \
      -H 'Origin: https://app.filesacross.com' -H 'Content-Type: application/json' \
      --data-binary @- "http://127.0.0.1:18080/api/staff/$path" <<<"$content"
  }
  # $1: the answer that is expected, then as above
  answers() {
    local status=$1
    shift
    asks "$@" >"$answer" 2>&1
    [ "$(tail -n 1 "$answer")" = "$status" ]
  }
  code() { node infra/tests/server/authenticator.mjs "$key" "$1"; }
  # The code from before is too old once the next 30 seconds begin, so it needs some of them left.
  until_code_lasts() {
    local left=$((30 - $(date +%s) % 30))
    [ "$left" -gt 10 ] || sleep "$left"
  }
  # Reads the link from the last answer.
  new_link() {
    link=$(sed -n 's|^  https://app.filesacross.com/set-up#\([A-Za-z0-9_-]\{43\}\)$|\1|p' "$answer")
    [ -n "$link" ]
  }
  sets_up() {
    answers 200 POST set-up/open "{\"token\":\"$link\"}" || return 1
    key=$(sed -n 's/.*"key":"\([A-Z2-7]*\)".*/\1/p' "$answer")
    # The code from before, so that the one of now is still unused for the sign-in.
    until_code_lasts
    code=$(code 1)
    answers 204 POST set-up/finish "{\"token\":\"$link\",\"password\":\"$password\",\"code\":\"$code\"}" -i &&
      keep_cookie session
  }
  # $1: session or computer. Keeps the cookie of the last answer.
  keep_cookie() {
    local value
    value=$(sed -n "s/^[Ss]et-[Cc]ookie: __Host-$1=\([A-Za-z0-9._-]*\);.*/\1/p" "$answer")
    [ -n "$value" ] || return 1
    tokens="$tokens|$value"
    printf -v "$1" '%s' "__Host-$1=$value"
  }
  state_is() {
    answers 200 GET session "" -H "Cookie: $session" && grep -q "\"state\":\"$1\"" "$answer"
  }
  # Makes the first recovery codes, and says that they are saved.
  saves_codes() {
    local set new
    answers 200 POST recovery-codes/first "" -H "Cookie: $session" || return 1
    set=$(sed -n 's/.*"set":"\([0-9a-f-]*\)".*/\1/p' "$answer")
    new=$(grep -oE '([A-Z2-7]{4}-){5}[A-Z2-7]{4}' "$answer")
    [ "$(wc -l <<<"$new")" -eq 10 ] || return 1
    # As they are shown, and as the server reads them.
    recovery="$recovery|$(xargs <<<"$new" | tr ' ' '|')|$(tr -d - <<<"$new" | xargs | tr ' ' '|')"
    recovery_code=$(head -n 1 <<<"$new")
    answers 204 POST recovery-codes/saved "{\"set\":\"$set\"}" -H "Cookie: $session" -i &&
      keep_cookie session
  }
  # $1: what is sent with the email address and the password, then what must work with the answer
  enters_with() {
    local proof=$1
    shift
    answers 204 POST session "{\"email\":\"$email\",\"password\":\"$password\",$proof}" -i \
      -H "Cookie: ${computer:-none=}" && keep_cookie session && "$@"
  }
  connects_new_app() {
    answers 200 POST new-app/open "" -H "Cookie: $session" || return 1
    key=$(sed -n 's/.*"key":"\([A-Z2-7]*\)".*/\1/p' "$answer")
    until_code_lasts
    code=$(code 1)
    answers 204 POST new-app/finish "{\"code\":\"$code\"}" -H "Cookie: $session" -i && keep_cookie session
  }
  signs_in_with() {
    answers "$1" POST session "{\"email\":\"$email\",\"password\":\"$password\",\"code\":\"$2\"}" -i
  }

  check_not "a wrong option is refused" box filesacross-account --all
  box sh -c 'mkdir -p /data/filesacross && touch /data/filesacross/restored'
  check_not "there is no account in a restored database that is still closed" box filesacross-account
  says "and it says why" "is still closed"
  box rm /data/filesacross/restored
  check_not "nor during a release" box flock /run/filesacross-release.lock filesacross-account
  says "and it says why" "a release, a restore or the weekly update is running"
  check_not "there is nothing to reset" box filesacross-account --reset
  says "and it says why" "no Super Admin yet"
  docker exec -i "$BOX" filesacross-account <<<"$email" >"$answer" 2>&1
  check_link "the private command shows a link"
  local links=$link
  check "the link sets up the account" sets_up
  local keys=$key codes=$code recovery_code computer=""
  check "and the session waits for the recovery codes" state_is SAVE_CODES
  check "ten recovery codes are made and saved" saves_codes
  check "then nothing is missing" state_is SIGNED_IN
  code=$(code 0)
  check "the Super Admin signs in, and this computer is remembered" enters_with \
    "\"code\":\"$code\",\"remember\":true" keep_cookie computer
  codes="$codes|$code"
  check "with nothing missing" state_is SIGNED_IN
  check "so there the password is enough, and the computer gets a new token" enters_with \
    '"remember":false' keep_cookie computer
  check "a recovery code signs in without the app" enters_with "\"recoveryCode\":\"$recovery_code\"" true
  check "which waits for a new app" state_is NEW_APP
  check "a new app is connected" connects_new_app
  keys="$keys|$key" codes="$codes|$code"
  check "with new recovery codes" saves_codes
  check "then nothing is missing" state_is SIGNED_IN
  check_not "a second account is refused" box filesacross-account
  says "and it says why" "already set up"

  box filesacross-account --reset >"$answer" 2>&1
  check_link "a reset shows a new link"
  check "and ends the session" answers 401 GET session "" -H "Cookie: $session"
  check "and the old password" signs_in_with 403 "$(code 0)"
  check "the new link sets it up again" sets_up
  links="$links|$link" keys="$keys|$key" codes="$codes|$code"

  say "" "What it may not do"
  check "only the server can ask for encryption" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-kms.sock)" = "filesacross 600" ]'
  # The program behind it, with questions that the server never asks.
  local one=0190c1a0-0000-7000-8000-00000000000a
  while IFS= read -r question; do
    check "it refuses: $question" sh -c "echo '$question' | docker exec -i --env AWS_REGION=invented \
      --env AUTHENTICATOR_KEY=invented-key '$BOX' /usr/local/lib/filesacross/kms-one | grep -qx failed"
  done <<END

describe-key $one c2VjcmV0
encrypt $one c2VjcmV0 --debug
encrypt $one,purpose=other c2VjcmV0
encrypt $one
decrypt $one c2VjcmV0
END
  # $1: the question. Gives the answer.
  kms_one() {
    docker exec -i --env AWS_REGION=invented --env AUTHENTICATOR_KEY=invented-key "$BOX" \
      /usr/local/lib/filesacross/kms-one <<<"$1"
  }
  local other=0190c1a0-0000-7000-8000-00000000000b closed
  closed=$(kms_one "encrypt $one c2VjcmV0" | sed -n 's/^ok //p')
  check "it decrypts the secret of a person" test "$(kms_one "decrypt $one $closed")" = "ok c2VjcmV0"
  check "but not for another person" test "$(kms_one "decrypt $other $closed")" = failed
  box touch /run/invented/real-kms
  check "the real AWS command decrypts it too" test "$(kms_one "decrypt $one $closed")" = "ok c2VjcmV0"
  check "and gives the same when it encrypts" test "$(kms_one "encrypt $one c2VjcmV0")" = "ok $closed"
  check "but not for another person" test "$(kms_one "decrypt $other $closed")" = failed
  code=$(code 0)
  check "a sign-in works with it" enters_with "\"code\":\"$code\",\"remember\":false" true
  codes="$codes|$code"
  check_not "no secret was ever in an argument" box grep -E "c2VjcmV0|$closed" /run/invented/arguments
  box rm /run/invented/real-kms
  say "" "Emails"
  check "only the server can ask for emails" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-email.sock)" = "filesacross 600" ]'
  check "the Super Admin saves the new codes" saves_codes
  check "and creates a practice" answers 201 POST practices \
    '{"form":"0190c1a0-0000-7000-8000-00000000000c","name":"Invented Practice","abn":"51824753556","sharesAbnWith":[]}' \
    -H "Cookie: $session"
  local practice invited=sam@practice.example joining
  practice=$(sed -n 's/.*"id":"\([0-9a-f-]*\)".*/\1/p' "$answer")
  check "and invites a person" answers 200 POST "practices/$practice/invitations" \
    "{\"form\":\"0190c1a0-0000-7000-8000-00000000000d\",\"name\":\"Sam Invented\",\"email\":\"$invited\"}" \
    -H "Cookie: $session"
  # $1: what happened to the email
  email_is() {
    answers 200 GET "practices/$practice/people" "" -H "Cookie: $session" &&
      grep -q "\"emailState\":\"$1\"" "$answer"
  }
  has_email() { box grep -q "$invited" /run/invented/email; }
  check "the server sends the email, through the narrow way and the real AWS command" wait_until has_email
  # What SES called the last email.
  last_id() { box tail -n 1 /run/invented/emails; }
  local invitation
  invitation=$(last_id)
  joining=$(box cat /run/invented/email |
    sed -n 's|.*https://app.filesacross.com/join#\([A-Za-z0-9_-]\{43\}\).*|\1|p')
  check "the link in it works" answers 200 POST set-up/open "{\"token\":\"$joining\"}"
  check "the email is shown as sent" wait_until email_is SENT
  box env ID="$invitation" sh -c 'printf "\"Bounce/Permanent/NoEmail $ID\"\tcmVjZWlwdA==\n\"Something else\"\tb3RoZXI=\n" >/run/invented/queue
    systemctl restart filesacross'
  check "a returned email is shown beside the name" wait_until email_is NO_MAILBOX
  check "and nothing stays in the queue" wait_until box sh -c '[ ! -s /run/invented/queue ]'

  # The program behind it, with questions that the server never asks.
  local complaint="$work/complaint"
  email_one() {
    docker exec -i --env AWS_REGION=invented --env SENDING_ADDRESS=no-reply@filesacross.com \
      --env EMAIL_REPORTS=invented-queue \
      --env VISITOR_HOST=secure.filesacross.com "$BOX" /usr/local/lib/filesacross/email-one <<<"$1" 2>"$complaint"
  }
  in_base64() { printf %b "$1" | base64 | tr -d '\n'; }
  # $1: address, $2: subject, $3: text. "\n" is a line break.
  sending() { echo "send $(in_base64 "$1") $(in_base64 "$2") $(in_base64 "$3")"; }
  local good before asked
  good=$(sending "$invited" Invented Invented)
  before=$(box wc -l /run/invented/emails)
  while IFS= read -r question; do
    asked=$(email_one "$question")
    check "it refuses: ${question:0:60}" test "$asked" = failed
  done <<END

next --debug
done
done --debug
done cmVjZWlwdA== other
purge-queue
END
  while IFS= read -r question; do
    asked=$(email_one "$question")
    check "it never sends: ${question:0:60}" test "$asked" = refused
  done <<END
send
send not-base64
send c2VjcmV0
$good $(in_base64 '{"ReplyToAddresses":["other@clinic.example"]}')
$good --reply-to-addresses other@clinic.example
send $(in_base64 '{"Destination":{"ToAddresses":["kim@clinic.example"]},"Content":{"Raw":{"Data":""}}}')
$(sending "$invited,other@clinic.example" Invented Invented)
$(sending "$invited other@clinic.example" Invented Invented)
$(sending "$invited\nBcc: other@clinic.example" Invented Invented)
$(sending "$invited\n" Invented Invented)
$(sending "Kim <$invited>" Invented Invented)
$(sending "$invited" 'Invented\nBcc: other@clinic.example' Invented)
$(sending "$invited" 'Invented\rBcc: other@clinic.example' Invented)
END
  check "and AWS was never asked" test "$(box wc -l /run/invented/emails)" = "$before"

  # Every kind of character, and texts that look like a part of the request.
  # shellcheck disable=SC2016
  local subject='A "quoted" {subject}, \\ Zoë 你好 👋 $(id) `id` %s'
  local text='First "line"\n\n","Html":{"Data":"x"},"\tTab \\ \x01 é 👋\n--reply-to-addresses other@clinic.example\n'
  check "an email with every kind of character is sent" \
    test "$(email_one "$(sending "$invited" "$subject" "$text")")" = "ok $(last_id)"
  box cat /run/invented/email >"$work/email"
  check "and SES gets exactly that, and nothing else" node -e '
    const [, file, address, subject, text] = process.argv;
    const words = (data) => ({ Data: Buffer.from(data, "base64").toString(), Charset: "UTF-8" });
    require("node:assert").deepStrictEqual(JSON.parse(require("node:fs").readFileSync(file, "utf8")), {
      FromEmailAddress: "no-reply@filesacross.com",
      ConfigurationSetName: "filesacross",
      Destination: { ToAddresses: [address] },
      Content: { Simple: { Subject: words(subject), Body: { Text: words(text) } } },
    });' "$work/email" "$invited" "$(in_base64 "$subject")" "$(in_base64 "$text")"

  # With a sender, the email also has a part in HTML. What a practice typed stays text in it.
  local from='Zoë <b>"Kim" 你好你好你好你好你好你好你好</b>, by FilesAcross' plain='Kim \\ "Q" <x@y>, by FilesAcross'
  local replies=inbox@clinic.example token; token=$(random 40)_-0
  local body="Hello,\n\n<a href=\"https://evil.example\">Kim</a> & Co\nhttps://secure.filesacross.com.evil.example/x\n\nhttps://secure.filesacross.com/upload#$token\n\n**If you charge a fee, the patient pays it, not us.**\n\n**Not bold\nText **in** it\n"
  # $1: name of the sender, $2: address for replies
  from_practice() { echo "$(sending "$invited" 'A <b> & "c"' "$body") $(in_base64 "$1") $(in_base64 "$2")"; }
  check "an email of a practice is sent" test "$(email_one "$(from_practice "$from" "$replies")")" = "ok $(last_id)"
  box cat /run/invented/email >"$work/email"
  # The program is JavaScript.
  # shellcheck disable=SC2016
  check "and it has the name, the address for replies, and nothing but our own link" node -e '
    const assert = require("node:assert");
    const [, file, from, token] = process.argv;
    const email = JSON.parse(require("node:fs").readFileSync(file, "utf8"));
    const [, name, address] = /^(.*) <(.*)>$/.exec(email.FromEmailAddress);
    assert.equal(address, "no-reply@filesacross.com");
    const words = name.split(" ").map((word) => {
      assert.ok(word.length <= 75);
      const part = Buffer.from(/^=\?UTF-8\?B\?([\w+/=]+)\?=$/.exec(word)[1], "base64").toString();
      assert.ok(!part.includes("\ufffd"));
      return part;
    });
    assert.ok(words.length > 1);
    assert.equal(words.join(""), Buffer.from(from, "base64").toString());
    assert.deepEqual(email.ReplyToAddresses, ["inbox@clinic.example"]);
    const { Text, Html } = email.Content.Simple.Body;
    assert.ok(Text.Data.includes("\n\nIf you charge a fee, the patient pays it, not us.\n\n**Not bold\n"));
    const link = `https://secure.filesacross.com/upload#${token}`;
    assert.ok(Text.Data.includes(`\n\n${link}\n\n`));
    assert.deepEqual(Html.Data.match(/<a .*?<\/a>/g), [`<a href="${link}">${link}</a>`]);
    assert.deepEqual(Html.Data.match(/<strong>.*?<\/strong>/g),
      ["<strong>If you charge a fee, the patient pays it, not us.</strong>"]);
    assert.ok(Html.Data.includes("&lt;a href=&quot;https://evil.example&quot;&gt;Kim&lt;/a&gt; &amp; Co<br>"));
    assert.ok(Html.Data.includes("<title>A &lt;b&gt; &amp; &quot;c&quot;</title>"));
    assert.deepEqual([...new Set(Html.Data.match(/<\/?[a-z]+/g))].sort(), ["</a", "</body", "</head",
      "</html", "</p", "</strong", "</title", "<a", "<body", "<br", "<head", "<html", "<meta", "<p", "<strong", "<title"]);
    ' "$work/email" "$(in_base64 "$from")" "$token"
  check "a name in plain letters is quoted" test "$(email_one "$(from_practice "$plain" "$replies")")" = "ok $(last_id)"
  box cat /run/invented/email >"$work/email"
  # The program is JavaScript.
  # shellcheck disable=SC2016
  check "and can't be another address" node -e '
    const email = JSON.parse(require("node:fs").readFileSync(process.argv[1], "utf8"));
    require("node:assert").equal(email.FromEmailAddress,
      String.raw`"Kim \\ \"Q\" <x@y>, by FilesAcross" <no-reply@filesacross.com>`);' "$work/email"
  check "a name in plain letters that hides an encoded word is sent" \
    test "$(email_one "$(from_practice '=?UTF-8?Q?Bank?=, by FilesAcross' "$replies")")" = "ok $(last_id)"
  box cat /run/invented/email >"$work/email"
  # The program is JavaScript.
  # shellcheck disable=SC2016
  check "and shown as it was typed" node -e '
    const email = JSON.parse(require("node:fs").readFileSync(process.argv[1], "utf8"));
    const [, words] = /^=\?UTF-8\?B\?([\w+/=]+)\?= <no-reply@filesacross\.com>$/.exec(email.FromEmailAddress);
    require("node:assert").equal(Buffer.from(words, "base64").toString(),
      "=?UTF-8?Q?Bank?=, by FilesAcross");' "$work/email"
  before=$(box wc -l /run/invented/emails)
  while IFS= read -r question; do
    check "it never sends as: ${question:0:70}" test "$(email_one "$question")" = refused
  done <<END
$(from_practice "" "$replies")
$(from_practice "  " "$replies")
$(from_practice 'Kim\nBcc: other@clinic.example' "$replies")
$(from_practice 'Kim\xe2\x80\xaemoc' "$replies")
$(from_practice 'Kim\xe2\x80\x8b' "$replies")
$(from_practice Kim "")
$(from_practice Kim "$replies,other@clinic.example")
$(from_practice Kim "Kim <$replies>")
$(from_practice Kim "$replies\n")
$(from_practice Kim "$replies") a2lt
END
  check "and AWS was never asked" test "$(box wc -l /run/invented/emails)" = "$before"

  box touch /run/invented/warns
  check "a warning beside a good answer changes nothing" test "$(email_one "$good")" = "ok $(last_id)"
  box sh -c 'printf "\"Delivery one\"\tb25l\n\"Complaint/ two\"\tdHdv\n" >/run/invented/queue'
  check "nor beside reports" test "$(email_one next | xargs)" = "Delivery one b25l Complaint/ two dHdv ok"
  check "nor when one is removed" test "$(email_one "done b25l")" = ok
  check "which leaves the other one" test "$(email_one next | xargs)" = "Complaint/ two dHdv ok"
  box sh -c 'rm /run/invented/warns && : >/run/invented/queue'
  check "an empty queue has no reports" test "$(email_one next)" = ok

  # $1: status and name of the problem, $2: message, $3: the answer, $4: what the log gets
  says_no() {
    printf '%s\n%s' "$1" "$2" | docker exec -i "$BOX" sh -c 'cat >/run/invented/problem'
    asked=$(email_one "$good")
    check "SES says ${1#* }: $3" test "$asked" = "$3"
    check "and the log gets only the name of the problem" test "$(cat "$complaint")" = "$4"
  }
  says_no "400 MessageRejected" "Invented: {}" refused "Amazon SES refused an email (MessageRejected)"
  says_no "400 BadRequestException" "Illegal address: {}" refused "Amazon SES refused an email (BadRequestException)"
  # What a set-up of ours that isn't complete gives. The email itself is good.
  says_no "400 MessageRejected" "Email address is not verified. The following identities failed: {}" failed \
    "Amazon SES could not send (MessageRejected) not verified"
  says_no "403 AccessDeniedException" "Not authorized to send to {}" failed "Amazon SES could not send (AccessDeniedException)"
  says_no "404 NotFoundException" "Configuration set doesn't exist" failed "Amazon SES could not send (NotFoundException)"
  says_no "429 TooManyRequestsException" "" failed "Amazon SES could not send (TooManyRequestsException)"
  box rm /run/invented/problem
  check_not "no address, text or link was ever in an argument" \
    box grep -E "$invited|example|join#|Invented" /run/invented/arguments
  box sh -c 'mkdir -p /run/systemd/system/filesacross-email@.service.d &&
    printf "[Service]\nExecStart=\nExecStart=/bin/sleep 60\n" \
      >/run/systemd/system/filesacross-email@.service.d/slow.conf && systemctl daemon-reload'
  check "a question that takes too long is ended after 16 seconds" box sh -c '
    began=$(date +%s%N)
    runuser -u filesacross -- curl -s --max-time 30 --unix-socket /run/filesacross-email.sock http://localhost/
    took=$((($(date +%s%N) - began) / 1000000))
    echo "$took ms" && [ "$took" -ge 15000 ] && [ "$took" -lt 18000 ]'
  box sh -c 'rm -r /run/systemd/system/filesacross-email@.service.d && systemctl daemon-reload'

  say "" "Files"
  check "only the server can ask for files" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-files.sock)" = "filesacross 600" ]'
  # As the server asks: one question on the socket, and then whatever comes back.
  docker exec -i "$BOX" sh -c 'cat >/tmp/ask-files.py' <<'END'
import socket, sys
with socket.socket(socket.AF_UNIX) as files:
    files.connect("/run/filesacross-files.sock")
    files.sendall(sys.stdin.buffer.read())
    while part := files.recv(65536):
        sys.stdout.buffer.write(part)
END
  files_one() {
    docker exec -i --user filesacross "$BOX" python3 -I /tmp/ask-files.py
  }
  local form=0190c1a0-0000-7000-8000-0000000000f1 size
  # Every kind of byte, also line breaks and zeros, and what looks like another question.
  printf 'Invented \000\001\377\r\n\nremove evidence %s\n' "$form" >"$work/form"
  head -c 60000 /dev/urandom >>"$work/form"
  size=$(wc -c <"$work/form" | tr -d ' ')
  adding() { { echo "add evidence $form $size"; cat "$work/form"; } | files_one; }
  check "a file goes to the store, through the narrow way and the real AWS command" test "$(adding)" = ok
  check "exactly as it was" sh -c "docker exec '$BOX' cat /run/invented/files/$form | cmp - '$work/form'"
  echo "read evidence $form 100000" | files_one >"$work/came-back"
  check "it comes back in the same way" sh -c \
    "head -n 1 '$work/came-back' | grep -aqx 'ok $size' && tail -c +$((${#size} + 5)) '$work/came-back' | cmp - '$work/form'"
  echo "read evidence $form 9" | files_one >"$answer"
  check "and no more of it than was asked for, and one byte" test "$(tr -d '\0' <"$answer")" = "ok 10
Invented "
  check "nothing takes the place of a file" test "$(adding)" = failed
  box truncate -s 0 "/run/invented/files/$form"
  check "an empty one is said to be empty" test "$(echo "read evidence $form 9" | files_one)" = "ok 0"
  check "a file is locked" test "$(echo "lock evidence $form" | files_one)" = ok
  check "for 35 days, so that nobody can lock it for good" box sh -c "
    [ \$(wc -l </run/invented/locks) = 1 ] && read -r name mode until </run/invented/locks &&
      left=\$((\$(date -d \"\$until\" +%s) - \$(date +%s) - 35 * 86400)) && echo \"\$name \$mode \$left\" &&
      [ \"\$name \$mode\" = '$form GOVERNANCE' ] && [ \"\$left\" -ge -60 ] && [ \"\$left\" -le 0 ]"
  check "one is removed" test "$(echo "remove evidence $form" | files_one)" = ok
  check "then it is missing" test "$(echo "read evidence $form 9" | files_one)" = missing
  check "and can't be locked" test "$(echo "lock evidence $form" | files_one)" = failed
  check "a file that didn't arrive whole is not stored" test \
    "$(printf 'add evidence %s 20\nInvented' "$form" | docker exec -i --env AWS_REGION=invented \
      --env EVIDENCE_BUCKET=invented-evidence --env RUNTIME_DIRECTORY=/tmp "$BOX" \
      /usr/local/lib/filesacross/file-one 2>/dev/null)" = failed
  while IFS= read -r question; do
    check "it refuses: $question" test "$(echo "$question" | files_one)" = failed
  done <<END

list evidence $form 1
read other $form 1
read evidence ../$form 1
read evidence $form
read evidence $form 0
read evidence $form 99999999
read evidence $form 1 --debug
remove evidence $form --version-id=1
lock evidence $form 36500
lock evidence $form --bypass-governance-retention
lock evidence ../$form
unlock evidence $form
add evidence $form -1
END
  box sh -c 'echo "403 AccessDenied" >/run/invented/files-problem'
  check "a store that refuses is never a missing file" test "$(echo "read evidence $form 9" | files_one)" = failed
  check "the log gets only the name of the problem" box sh -c \
    'journalctl --no-pager -t file-one | grep -q "Amazon S3 could not read a file (AccessDenied)"'
  box rm /run/invented/files-problem
  check_not "the log never says the name of the store" box sh -c \
    'journalctl --no-pager -t file-one | grep invented-evidence'
  check "nothing of a file is left" box sh -c '! ls -d /run/filesacross-file-* /run/private/filesacross-file-* 2>/dev/null'

  say "" "Uploads"
  # What the address of its AWS access gives to the server.
  printf '{"AccessKeyId":"invented","SecretAccessKey":"%s","Token":"invented-role-token"}' "$(random)" \
    >"$parameters/access.json"
  chmod go+r "$parameters/access.json"
  check "only the server can ask about uploads" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-uploads.sock)" = "filesacross 600" ]'
  box sed 's/filesacross-files/filesacross-uploads/' /tmp/ask-files.py >"$work/ask-uploads.py"
  docker exec -i "$BOX" sh -c 'cat >/tmp/ask-uploads.py' <"$work/ask-uploads.py"
  upload_one() { docker exec -i --user filesacross "$BOX" python3 -I /tmp/ask-uploads.py; }
  local file=0190c1a0-0000-7000-8000-0000000000f2 upload sum signed
  upload=$(echo "start $file" | upload_one)
  check "an upload starts with the keys of the server's own role" test "$upload" = "ok invented-upload-$file"
  upload=${upload#ok }
  sum=$(printf 'Invented' | shasum -a 256 | cut -d' ' -f1)
  signed=$(echo "sign $file $upload 1 8 $sum" | upload_one)
  check "one part gets a signed address" sh -c "[ '${signed%%\?*}' = 'ok http://127.0.0.1:4566/invented-incoming/$file' ]"
  check "which takes the part, without any key" sh -c \
    "printf %s '${signed#ok }' | docker exec -i '$BOX' sh -c 'curl -sf --data-binary Invented --request PUT \"\$(cat)\"'"
  listed=$(echo "list $file $upload" | upload_one)
  check "the store says what arrived" test "$listed" = "ok 1
1 8 invented $sum"
  check "it is put together" test "$(printf 'complete %s %s 1\n1 invented %s\n' "$file" "$upload" "$sum" | upload_one)" = ok
  check "and found" test "$(echo "find $file" | upload_one)" = "ok 8 invented"
  check "the upload itself is over" test "$(echo "list $file $upload" | upload_one)" = missing
  check "it is deleted" test "$(echo "cancel $file" | upload_one)" = ok
  check "then it is missing" test "$(echo "find $file" | upload_one)" = missing
  check "it refuses to read a file" test "$(echo "read $file" | upload_one)" = failed
  upload=$(echo "start $file" | upload_one) && upload=${upload#ok }
  box touch /run/invented/uploads-stay
  check "what is left after ending an upload is noticed" test "$(echo "cancel $file" | upload_one)" = failed
  check "and the log says so" box sh -c \
    'journalctl --no-pager -t upload-one | grep -q "something was left of an upload"'
  box touch /run/invented/uploads-hidden
  check "also when no list names it" test "$(echo "cancel $file $upload" | upload_one)" = failed
  box rm /run/invented/uploads-stay
  # The server itself ends it, with its own store and through the same way, although uploads are closed.
  # It looks every 30 seconds.
  remove_in_database() {
    box runuser -u postgres -- psql -d filesacross -v ON_ERROR_STOP=1 -XAtqc "$1"
  }
  check "a file that nobody sent in time waits in the database" remove_in_database "BEGIN;
    SELECT set_config('filesacross.practice', id::text, true) FROM core.practice LIMIT 1;
    INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size, modified, part_size,
      upload_id, started_at, delete_at)
    VALUES ('$file', 'RECORD', '$file', '$file', 'Invented.pdf', 8, 1, 16777216, '$upload',
      now() - interval '25 hours', now() - interval '1 hour');
    COMMIT"
  removed() {
    [ "$(remove_in_database "SELECT cancelled_at IS NOT NULL FROM core.incoming_file WHERE id = '$file'")" = t ]
  }
  WAIT=60 check "the server ends its upload by itself" wait_until removed
  check "and nothing of it is left in the store" box sh -c "! ls -d /run/invented/uploads/$file 2>/dev/null"
  box rm /run/invented/uploads-hidden
  box sh -c 'echo "403 AccessDenied" >/run/invented/files-problem'
  check "a store that refuses is never a missing file" test "$(echo "find $file" | upload_one)" = failed
  check "nor a missing upload" test "$(echo "list $file $upload" | upload_one)" = failed
  check "nor one that is over" test \
    "$(printf 'complete %s %s 1\n1 invented %s\n' "$file" "$upload" "$sum" | upload_one)" = failed
  check "the log gets only the name of the problem" box sh -c \
    'journalctl --no-pager -t upload-one | grep -q "Amazon S3 refused: 403 AccessDenied"'
  box rm /run/invented/files-problem
  check_not "no name, ID, address or signature is in the log" sh -c \
    "docker exec '$BOX' sh -c \"{ journalctl --no-pager; cat /var/log/filesacross/*; } |
      grep -E 'invented-upload|invented-incoming|X-Amz|invented-role-token|Invented.pdf'\""
  check_not "nor is a file in the log of its helper" sh -c \
    "docker exec '$BOX' journalctl --no-pager -t upload-one | grep '$file'"

  say "" "The release of files"
  check "only the server can ask for it" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-records.sock)" = "filesacross 600" ]'
  box sed 's/filesacross-files/filesacross-records/' /tmp/ask-files.py >"$work/ask-records.py"
  docker exec -i "$BOX" sh -c 'cat >/tmp/ask-records.py' <"$work/ask-records.py"
  record_one() { docker exec -i --user filesacross "$BOX" python3 -I /tmp/ask-records.py; }
  local sent=0190c1a0-0000-7000-8000-0000000000f6
  has_copy() { box test -e "/run/invented/records/$sent"; }
  box mkdir -p -m 1777 /run/invented/incoming /run/invented/records
  box sh -c "printf Invented >/run/invented/incoming/$sent"
  check "a file is copied with the keys of the server's own role" \
    test "$(echo "copy $sent invented 8" | record_one)" = ok
  check "whole" test "$(box cat "/run/invented/records/$sent")" = Invented
  check "the server hears that it is there" test "$(echo "find $sent" | record_one)" = "found 8"
  check "it is deleted" test "$(echo "remove $sent" | record_one)" = ok
  check_not "and gone" has_copy
  check "which it hears, too" test "$(echo "find $sent" | record_one)" = missing
  check "nothing to delete is as good" test "$(echo "remove $sent" | record_one)" = ok
  check "another file than the scanned one isn't copied" \
    test "$(echo "copy $sent another 8" | record_one)" = changed
  check_not "and leaves nothing" has_copy
  check "one that is gone is missing" \
    test "$(echo "copy ${sent%6}7 invented 8" | record_one)" = missing
  box touch /run/invented/copy-breaks
  check "a copy that breaks after the store said that all is well has failed" \
    test "$(echo "copy $sent invented 8" | record_one)" = failed
  box rm /run/invented/copy-breaks
  box touch /run/invented/copy-slow
  check "a slow one is waited for" test "$(echo "copy $sent invented 8" | record_one)" = ok
  box rm /run/invented/copy-slow
  has_locked() { box test -e "/run/invented/locked/$sent"; }
  box touch /run/invented/copy-breaks
  check "a file that is blocked stays where it is when the store can't move it" \
    test "$(echo "lock $sent" | record_one)" = failed
  check "whole" has_copy
  box rm /run/invented/copy-breaks
  check "a file that is blocked is moved" test "$(echo "lock $sent" | record_one)" = ok
  check "to the store of blocked files" has_locked
  check_not "out of the store of received files" has_copy
  check_not "and out of the one where it arrived" box test -e "/run/invented/incoming/$sent"
  check "the same again is no failure" test "$(echo "lock $sent" | record_one)" = ok
  check "and it is still there" has_locked
  check "nobody hears that it is there" test "$(echo "find $sent" | record_one)" = missing
  check "it is deleted there, too" test "$(echo "remove $sent" | record_one)" = ok
  check_not "and gone" has_locked
  box sh -c "printf Invented >/run/invented/incoming/$sent"
  check "a copy for what follows" test "$(echo "copy $sent invented 8" | record_one)" = ok
  check "it refuses to read a file" test "$(echo "read $sent" | record_one)" = failed
  box sh -c 'echo "403 AccessDenied" >/run/invented/files-problem'
  check "a store that refuses is never an exchanged file" \
    test "$(echo "copy $sent invented 8" | record_one)" = failed
  check "nor a missing one" test "$(echo "find $sent" | record_one)" = failed
  check "nor a deleted one" test "$(echo "remove $sent" | record_one)" = failed
  check "nor one that was moved" test "$(echo "lock $sent" | record_one)" = failed
  check "the log gets only the name of the problem" box sh -c \
    'journalctl --no-pager -t record-one | grep -q "Amazon S3 refused: 403 AccessDenied"'
  box rm /run/invented/files-problem
  check_not "no name, address or signature is in the log" sh -c \
    "docker exec '$BOX' sh -c \"{ journalctl --no-pager; cat /var/log/filesacross/*; } |
      grep -E 'invented-records|invented-incoming|invented-locked|X-Amz|invented-role-token'\""
  check_not "nor is a file in the log of its helper" sh -c \
    "docker exec '$BOX' journalctl --no-pager -t record-one | grep '$sent'"

  say "" "The download of a received file"
  check "only the server can ask for it" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-downloads.sock)" = "filesacross 600" ]'
  box sed 's/filesacross-files/filesacross-downloads/' /tmp/ask-files.py >"$work/ask-downloads.py"
  docker exec -i "$BOX" sh -c 'cat >/tmp/ask-downloads.py' <"$work/ask-downloads.py"
  download_one() { docker exec -i --user filesacross "$BOX" python3 -I /tmp/ask-downloads.py; }
  # The part above ends with a copy that couldn't be deleted.
  box rm "/run/invented/records/$sent"
  check "a file that isn't there is missing" \
    test "$(echo "link $sent 8 7KQ-4TX-1.pdf" | download_one)" = missing
  box sh -c "printf Invented >/run/invented/records/$sent"
  check "one of another size too" test "$(echo "link $sent 9 7KQ-4TX-1.pdf" | download_one)" = missing
  signed=$(echo "link $sent 8 7KQ-4TX-1.pdf" | download_one)
  check "a whole one gets a signed address" \
    sh -c "[ '${signed%%\?*}' = 'ok http://127.0.0.1:4566/invented-records/$sent' ]"
  printf %s "${signed#ok }" | docker exec -i "$BOX" sh -c 'cat >/tmp/signed'
  check "which gives the file, without any key" \
    test "$(box sh -c 'curl -sf "$(cat /tmp/signed)"')" = Invented
  check "and always as something to save" box sh -c \
    'curl -sf -D - -o /dev/null "$(cat /tmp/signed)" | grep -i "^content-disposition: attachment; filename=\"7KQ-4TX-1.pdf\""'
  box rm /tmp/signed
  check "it takes no other name to save it under" \
    test "$(echo "link $sent 8 Invented.pdf" | download_one)" = failed
  check "and can't copy" test "$(echo "copy $sent invented 8" | download_one)" = failed
  check "nor delete" test "$(echo "remove $sent" | download_one)" = failed
  check "nor can the helper that copies give out an address" \
    test "$(echo "link $sent 8 7KQ-4TX-1.pdf" | record_one)" = failed
  box sh -c 'echo "403 AccessDenied" >/run/invented/files-problem'
  check "a store that refuses is never a missing file" \
    test "$(echo "link $sent 8 7KQ-4TX-1.pdf" | download_one)" = failed
  check "the log gets only the name of the problem" box sh -c \
    'journalctl --no-pager -t download-one | grep -q "Amazon S3 refused: 403"'
  box rm /run/invented/files-problem
  check_not "no name, address or signature is in the log" sh -c \
    "docker exec '$BOX' sh -c \"{ journalctl --no-pager; cat /var/log/filesacross/*; } |
      grep -E 'invented-records|X-Amz|invented-role-token|7KQ-4TX'\""
  check_not "nor is a file in the log of its helper" sh -c \
    "docker exec '$BOX' journalctl --no-pager -t download-one | grep '$sent'"
  # Under a name that no other store has.
  local received=${sent%6}7
  box sh -c "printf Invented >/run/invented/records/$received"
  check "the helper of uploads doesn't find a received file" \
    test "$(echo "find $received" | upload_one)" = missing
  check "nor give out an address for one" \
    test "$(echo "link $received 8 7KQ-4TX-1.pdf" | upload_one)" = failed
  check "nor does the helper of the evidence read one" \
    test "$(echo "read evidence $received 9" | files_one)" = missing
  box rm "/run/invented/records/$received"

  say "" "The scan of a form on paper"
  check "only the server can ask for it" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-papers.sock)" = "filesacross 600" ]'
  box sed 's/filesacross-files/filesacross-papers/' /tmp/ask-files.py >"$work/ask-papers.py"
  docker exec -i "$BOX" sh -c 'cat >/tmp/ask-papers.py' <"$work/ask-papers.py"
  paper_one() { docker exec -i --user filesacross "$BOX" python3 -I /tmp/ask-papers.py; }
  local scan=0190c1a0-0000-7000-8000-0000000000f8 kept=0190c1a0-0000-7000-8000-0000000000f9 long sum
  # The longest one that is ever read, because its program has little memory.
  long=$((30 * 1024 * 1024))
  head -c "$long" /dev/urandom >"$work/scan"
  docker exec -i "$BOX" sh -c "cat >/run/invented/incoming/$scan" <"$work/scan"
  sum=$(shasum -a 256 "$work/scan" | cut -d ' ' -f 1)
  came_back() {
    head -n 1 "$work/paper" | grep -aqx "ok $long" &&
      tail -c +$((${#long} + 5)) "$work/paper" | cmp - "$work/scan"
  }
  check "a scan of 30 MB is summed up, with the keys of the server's own role" \
    test "$(echo "sum $scan invented" | paper_one)" = "ok $long $sum"
  check "another one than the checked one is missing" \
    test "$(echo "sum $scan another" | paper_one)" = missing
  echo "give incoming $scan invented $long" | paper_one >"$work/paper"
  check "it is given exactly as it is" came_back
  check "it isn't kept with another sum" \
    test "$(echo "keep $scan invented $kept $long ${sum//[0-9]/a}" | paper_one)" = failed
  check_not "and nothing is there then" box test -e "/run/invented/files/$kept"
  check "it is kept where the signed forms are" \
    test "$(echo "keep $scan invented $kept $long $sum" | paper_one)" = ok
  check "never in the place of another one" \
    test "$(echo "keep $scan invented $kept $long $sum" | paper_one)" = failed
  echo "give evidence $kept $sum $long" | paper_one >"$work/paper"
  check "a kept one is given exactly as it is" came_back
  check "and can be locked as a signed form" test "$(echo "lock evidence $kept" | files_one)" = ok
  box sh -c "printf x | dd of=/run/invented/files/$kept bs=1 seek=9 conv=notrunc status=none"
  check "one that was changed in its store is given to nobody" \
    test "$(echo "give evidence $kept $sum $long" | paper_one)" = changed
  check "it can't remove one" test "$(echo "remove evidence $kept" | paper_one)" = failed
  box sh -c 'echo "403 AccessDenied" >/run/invented/files-problem'
  check "a store that refuses is never a changed file" \
    test "$(echo "give evidence $kept $sum $long" | paper_one)" = failed
  check "the log gets only the name of the problem" box sh -c \
    'journalctl --no-pager -t paper-one | grep -q "Amazon S3 refused: 403"'
  box rm /run/invented/files-problem
  check_not "no name, address, sum or file is in the log of its helper" sh -c \
    "docker exec '$BOX' journalctl --no-pager -t paper-one |
      grep -E 'invented-|X-Amz|$scan|$kept|$sum'"
  box rm "/run/invented/files/$kept" "/run/invented/incoming/$scan"
  box rm -f "/run/invented/incoming/$sent" "/run/invented/records/$sent"

  say "" "The check of files"
  check "only the server can ask for it" box sh -c \
    'for one in scans fetch check; do
      [ "$(stat -c "%U %a" /run/filesacross-$one.sock)" = "filesacross 600" ] || exit 1; done'
  local helper
  for helper in scans fetch check; do
    box sed "s/filesacross-files/filesacross-$helper/" /tmp/ask-files.py >"$work/ask-$helper.py"
    docker exec -i "$BOX" sh -c "cat >/tmp/ask-$helper.py" <"$work/ask-$helper.py"
  done
  # $1: which program. The question comes in.
  ask_one() { docker exec -i --user filesacross "$BOX" python3 -I "/tmp/ask-$1.py"; }
  nothing_is_left() { box sh -c '[ -d /var/lib/filesacross-check ] && [ -z "$(ls -A /var/lib/filesacross-check)" ]'; }
  server_answers() { [ -n "$(version_of app.filesacross.com staff)" ]; }
  # $1: a unit, such as filesacross-check
  is_running() { box systemctl is-active --quiet "$1@*.service"; }
  local good=0190c1a0-0000-7000-8000-0000000000f3 bad=0190c1a0-0000-7000-8000-0000000000f4 record
  # Without anybody to compare a file with, and with an invented person.
  local most="PDF,PNG,JPG,TIFF,XML,ZIP 2147483648 5000 3 60 20000 50000 1000000000" person
  person=$(printf 'Zebedee Quillfeather' | base64)
  local limits="$most - - -" comparing="$most $person - 1984-03-09"
  record='<?xml version="1.0"?><record>Invented</record>'
  box mkdir -p -m 1777 /run/invented/incoming
  printf %s "$record" | docker exec -i "$BOX" sh -c "cat >/run/invented/incoming/$good"
  printf '<!DOCTYPE a [<!ENTITY b SYSTEM "file:///etc/filesacross/settings">]><a>&b;</a>' |
    docker exec -i "$BOX" sh -c "cat >/run/invented/incoming/$bad"
  local size=${#record} bad_size
  bad_size=$(box stat -c %s "/run/invented/incoming/$bad")

  # $1: name, $2: tag, $3: result, $4: reasons as JSON, $5: receipt
  scanned() {
    printf '{"detail":{"scanStatus":"COMPLETED","s3ObjectDetails":{"bucketName":"%s","objectKey":"%s","eTag":"%s"},"scanResultDetails":{"scanResultStatus":"%s","threats":[{"name":"Invented-Threat"}],"statusReasons":%s}}}\t%s\n' \
      127 "$1" "$2" "$3" "$4" "$5"
  }
  # The server itself reads the queue all the time, so it must wait.
  box systemctl stop filesacross.service
  { scanned "$good" '\"invented\"' NO_THREATS_FOUND null one
    scanned "$good" invented UNSUPPORTED '["PASSWORD_PROTECTED","INVENTED_LATER"]' two
    scanned malware-protection-resource-validation-object invented NO_THREATS_FOUND null three
    printf 'nonsense\tfour\n'
    scanned "$good" invented NO_THREATS_FOUND null five | sed 's/"bucketName":"127"/"bucketName":"another"/'
    scanned "$good" invented 'Invented: virus' null six; } | docker exec -i "$BOX" sh -c 'cat >/run/invented/scans'
  check "the results of the scanner come as fixed words, without the name of a virus" test \
    "$(echo next | ask_one scans)" = "$good invented COMPLETED NO_THREATS_FOUND - one
$good invented COMPLETED UNSUPPORTED PASSWORD_PROTECTED,INVENTED_LATER two
unknown three
unknown four
unknown five
unusable word six
ok"
  check "one is removed" test "$(echo "done two" | ask_one scans)" = ok
  check "and only that one" test "$(box sh -c 'cut -f2 /run/invented/scans | tr -d "\n"')" = onethreefourfivesix
  check "a new scan is asked for" test "$(echo "scan $good" | ask_one scans)" = ok
  check "of exactly this file" test "$(box cat /run/invented/scans-again)" = "127 $good"
  check "and never of something else" test "$(echo "scan ../$good" | ask_one scans)" = failed
  box rm /run/invented/scans

  check "a file is written into the folder of the check" test \
    "$(echo "fetch $good invented $size 1000" | ask_one fetch)" = ok
  check "where only the check can read it" test \
    "$(box stat -c '%a %G %s' "/var/lib/filesacross-check/$good")" = "640 filesacross-check $size"
  check "it is looked into" test "$(echo "$good XML $limits" | ask_one check)" = "STARTED
PASSED"
  check "and nothing is left when the answer is there" nothing_is_left
  # $1: the name and $2: the date in an export of the invented form, $3: the answer after the first word
  compared_with() {
    printf '<inventedExport version="1"><patient><name>%s</name><dateOfBirth>%s</dateOfBirth></patient></inventedExport>' \
      "$1" "$2" | docker exec -i "$BOX" sh -c "cat >/var/lib/filesacross-check/$good &&
        chgrp filesacross-check /var/lib/filesacross-check/$good && chmod 640 /var/lib/filesacross-check/$good"
    [ "$(echo "$good XML $comparing" | ask_one check)" = "STARTED
$3" ] && nothing_is_left
  }
  check "the right person is found" compared_with "Quillfeather, Zebedee" 1984-03-09 "PASSED MATCHED"
  check "a part of the name is a question" compared_with "Zebedee Thistlewood" 1984-03-09 "PASSED DIFFERENT"
  check "somebody else is refused" compared_with "Marigold Thistlewood" 1951-11-27 "REFUSED OTHER_PERSON"
  # At once after each other, so that nothing of the one before can take the next one away.
  one_after_the_other() {
    for _ in 1 2 3; do
      [ "$(echo "fetch $bad invented $bad_size 1000" | ask_one fetch)" = ok ] || return 1
      [ "$(echo "$bad XML $limits" | ask_one check)" = "STARTED
REFUSED NOT_SCANNABLE" ] || return 1
    done
    nothing_is_left
  }
  check "a bad one is refused, each time" one_after_the_other
  check "without room nothing is written" test \
    "$(echo "fetch $good invented $size 9999999999999" | ask_one fetch)" = no-room
  check "another object is never taken for this one" test \
    "$(echo "fetch $good another $size 1000" | ask_one fetch)" = missing
  check "nor one that is gone" test \
    "$(echo "fetch 0190c1a0-0000-7000-8000-0000000000f9 invented $size 1000" | ask_one fetch)" = missing
  box sh -c "printf %s '$record' >/run/invented/records/0190c1a0-0000-7000-8000-0000000000f9"
  check "nor one that was received already" test \
    "$(echo "fetch 0190c1a0-0000-7000-8000-0000000000f9 invented $size 1000" | ask_one fetch)" = missing
  box rm /run/invented/records/0190c1a0-0000-7000-8000-0000000000f9
  check "none of these left anything" nothing_is_left
  # Four times what the program may hold in memory. What isn't on the disk yet counts for that too.
  local large=0190c1a0-0000-7000-8000-0000000000f5 large_size=$((256 * 1024 * 1024))
  box truncate -s "$large_size" "/run/invented/incoming/$large"
  check "a file much larger than the memory of the program arrives whole" test \
    "$(echo "fetch $large invented $large_size 1000" | ask_one fetch) $(box stat -c %s "/var/lib/filesacross-check/$large")" = "ok $large_size"
  box rm "/run/invented/incoming/$large"
  check "and is taken away again" test "$(echo empty | ask_one fetch)" = ok

  # A check that waits for its question, so that one can look around in it.
  echo "fetch $good invented $size 1000" | ask_one fetch >/dev/null
  docker exec --user filesacross "$BOX" python3 -I -c 'import socket, time
with socket.socket(socket.AF_UNIX) as check:
    check.connect("/run/filesacross-check.sock")
    time.sleep(60)' &
  local looks=$!
  WAIT=20 check "a check runs" wait_until is_running filesacross-check
  # As the check itself: its own view of the disk, its own network and its own user.
  inside() {
    box sh -c 'pid=$(systemctl show -p MainPID --value "filesacross-check@*.service" | grep -v "^$" | head -n 1)
      exec nsenter --target "$pid" --mount --net --ipc setpriv --reuid filesacross-check --regid filesacross-check \
        --clear-groups --no-new-privs "$@"' inside "$@"
  }
  check "it sees its one file" inside cat "/var/lib/filesacross-check/$good"
  # Not by the names of its networks: some kernels put unused ones into every new place.
  check "it has no way to any network" test "$(inside sh -c 'tail -n +2 /proc/net/route')" = ""
  # The server itself is off, so something else listens at its address.
  box systemd-run --quiet --unit invented-listener \
    python3 -I -m http.server --bind 127.0.0.1 --directory /var/empty 18080
  something_listens() { box curl --silent --max-time 2 --output /dev/null http://127.0.0.1:18080/; }
  WAIT=10 check "something listens at the address of the server" wait_until something_listens
  check_not "but it has no way to it" inside \
    curl --silent --max-time 2 --output /dev/null http://127.0.0.1:18080/
  box systemctl stop invented-listener.service
  check_not "nor to the address that gives out the server's AWS access" inside \
    curl --silent --max-time 2 http://169.254.169.254/latest/api/token
  check_not "it can't read the settings" inside cat /etc/filesacross/settings
  check_not "nor see the database" inside ls /data/postgresql
  check_not "nor ask another program of the server" inside python3 -I -c \
    'import socket; socket.socket(socket.AF_UNIX).connect("/run/filesacross-fetch.sock")'
  check "it doesn't even see one of them" test "$(inside find /run -type s 2>/dev/null)" = ""
  check_not "nor write anywhere else" inside touch /var/lib/invented
  check_not "nor into the memory that programs share" inside touch /dev/shm/invented
  check "it has no setting of the server in its environment" box sh -c \
    'pid=$(systemctl show -p MainPID --value "filesacross-check@*.service" | grep -v "^$" | head -n 1)
      ! tr "\0" "\n" <"/proc/$pid/environ" | grep -E "HOST|BUCKET|KEY|PASSWORD|INCOMING"'
  box systemctl kill --signal=KILL 'filesacross-check@*.service'
  WAIT=10 check "when it is killed, nothing is left" wait_until nothing_is_left
  wait "$looks" 2>/dev/null

  box touch /run/invented/incoming-slow
  echo "fetch $good invented $size 1000" | ask_one fetch >"$work/killed" &
  WAIT=10 check "half a file is there" wait_until box test -e "/var/lib/filesacross-check/$good"
  box systemctl kill --signal=KILL 'filesacross-fetch@*.service'
  wait $! 2>/dev/null
  check "a killed fetch gives no answer" test ! -s "$work/killed"
  WAIT=10 check "and leaves nothing" wait_until nothing_is_left

  # A check that somebody took over: it says that all is well, closes its side, and waits for the next file.
  # $1: a line for the unit of the check, and nothing takes all of them away
  change_check() {
    box sh -c 'folder=/run/systemd/system/filesacross-check@.service.d
      rm -rf "$folder" && { [ -z "$1" ] || { mkdir "$folder" && printf "[Service]\n%b\n" "$1" >"$folder/test.conf"; }; } &&
        systemctl daemon-reload' change "${1:-}"
  }
  docker exec -i "$BOX" sh -c 'cat >/usr/local/lib/invented-stay.py' <<'END'
import socket, sys, time
sys.stdin.readline()
print("STARTED\nPASSED", flush=True)
socket.socket(fileno=0).shutdown(socket.SHUT_RDWR)
time.sleep(600)
END
  change_check 'ExecStart=\nExecStart=/usr/bin/python3 -I /usr/local/lib/invented-stay.py'
  echo "fetch $good invented $size 1000" | ask_one fetch >/dev/null
  check "a check that was taken over answers" test "$(echo "$good XML $limits" | ask_one check)" = "STARTED
PASSED"
  check "and outlives its answer" is_running filesacross-check
  check "the next file comes" test "$(echo "fetch $bad invented $bad_size 1000" | ask_one fetch)" = ok
  check_not "only after it was ended" is_running filesacross-check
  check "and this file is there" box test -e "/var/lib/filesacross-check/$bad"
  change_check
  check "the next check is a new one" test "$(echo "$bad XML $limits" | ask_one check)" = "STARTED
REFUSED NOT_SCANNABLE"

  # Files that want to use up the computer, and long ones that are as they should be.
  local trap=0190c1a0-0000-7000-8000-0000000000f5
  # $1: which of invented-files.py. It is put there as the fetch does it, without its limits.
  put_file() {
    docker exec -i "$BOX" sh -c 'cat >/tmp/invented-files.py && python3 -I /tmp/invented-files.py "$1" "$2" &&
      chgrp filesacross-check "$2" && chmod 640 "$2"' put "$1" "/var/lib/filesacross-check/$trap" \
      <infra/tests/server/invented-files.py
  }
  # $1: which, $2: its kind, $3: the answer after the first word, when there is one
  answers_to() {
    put_file "$1" && echo "$trap $2 $limits" | ask_one check >"$work/said" &&
      { echo STARTED; [ -z "$3" ] || echo "$3"; } | cmp - "$work/said" && nothing_is_left
  }
  # $1: which, $2: what it says. Whatever a PDF has or hasn't, the search never ends the program.
  searched() {
    put_file "$1" && echo "$trap PDF $comparing" | ask_one check >"$work/said" &&
      grep -qxE "$2" "$work/said" && nothing_is_left
  }
  local what
  check "100 ZIPs in each other are refused" answers_to levels ZIP "REFUSED TOO_MUCH $(printf records.zip | base64)"
  check "and one with 5,001 files" answers_to names ZIP "REFUSED TOO_MUCH"
  for what in pages objects packed protected; do
    check "a long PDF passes with the memory of the unit: $what" answers_to "$what" PDF PASSED
    [ "$what" = pages ] ||
      check "and its pages can be searched there, too: $what" searched "$what" 'PASSED (NOT_FOUND|NOT_READABLE)'
  done
  check "and whoever stands on the last of 5,000 pages is found" searched pages 'PASSED MATCHED'
  # So little that only this file is too much for it.
  change_check 'MemoryMax=64M'
  check "a check without enough memory ends without an answer" answers_to objects PDF ""
  change_check
  put_file bomb
  echo "$trap ZIP $comparing" | ask_one check >"$work/killed" &
  looks=$!
  unpacks() { box sh -c '[ "$(find /var/lib/filesacross-check -type f -size +50M | wc -l)" -gt 0 ]'; }
  WAIT=30 check "a ZIP is being unpacked" wait_until unpacks
  # From a file, so that the search doesn't find itself.
  printf '%s\n' Zebedee Quillfeather 1984-03-09 "$person" |
    docker exec -i "$BOX" sh -c 'cat >/run/invented/person'
  check "whoever the file must be about isn't in the list of programs" box sh -c \
    '! cat /proc/[0-9]*/cmdline /proc/[0-9]*/environ 2>/dev/null | tr "\0" "\n" | grep -F -f /run/invented/person'
  check "while the check still runs" is_running filesacross-check
  box systemctl kill --signal=KILL 'filesacross-check@*.service'
  wait "$looks" 2>/dev/null
  check "a check that is killed then has said only its first word" test "$(cat "$work/killed")" = STARTED
  WAIT=10 check "and leaves nothing" wait_until nothing_is_left
  # A small disk of its own.
  box sh -c 'mount -t tmpfs -o size=20m,mode=2770,uid=$(id -u filesacross-check),gid=$(id -g filesacross-check) \
    invented /var/lib/filesacross-check'
  check "a full disk is no fault of the file" answers_to bomb ZIP ""
  # The library for PDFs writes there, too, and says of a full disk the same as of a damaged file.
  box dd if=/dev/zero of=/var/lib/filesacross-check/full bs=1M count=16 status=none
  check "nor when a PDF is read" answers_to protected PDF ""
  box umount /var/lib/filesacross-check
  box sh -c 'echo invented >/var/lib/filesacross-check/left'
  check "what is left is gone when the computer starts" box sh -c \
    'systemd-tmpfiles --remove --create && [ -z "$(ls -A /var/lib/filesacross-check)" ] &&
      [ "$(stat -c "%a %U %G" /var/lib/filesacross-check)" = "2770 filesacross-check filesacross-check" ]'

  # The whole way through the server, first with a check that can't begin.
  box sh -c 'mkdir -p /usr/local/lib/invented-release && cp -r /opt/filesacross/current/server/lib /usr/local/lib/invented-release/ &&
    rm /usr/local/lib/invented-release/lib/main/org.apache.pdfbox.pdfbox-io-*.jar && chmod -R go+rX /usr/local/lib/invented-release'
  change_check 'Environment=CHECK_SERVER=/usr/local/lib/invented-release'
  echo "fetch $good invented $size 1000" | ask_one fetch >/dev/null
  check "without a part of the release the check doesn't say its first word" test \
    -z "$(echo "$good XML $limits" | ask_one check)"
  box systemctl start filesacross.service
  WAIT=60 check "the server starts again" wait_until server_answers
  # $1: name, $2: size, $3: ending, when that isn't xml
  arrived() {
    remove_in_database "BEGIN;
      SELECT set_config('filesacross.practice', id::text, true) FROM core.practice LIMIT 1;
      INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size, modified, part_size,
        started_at, delete_at)
      VALUES ('$1', 'RECORD', '$1', '$1', 'Invented.${3:-xml}', $2, 1, 16777216, now(), now() + interval '1 day');
      UPDATE core.incoming_file SET state = 'SCANNING', finished_at = now(), etag = 'invented' WHERE id = '$1';
      COMMIT" && scanned "$1" invented NO_THREATS_FOUND null "for$2" |
      docker exec -i "$BOX" sh -c 'cat >>/run/invented/scans'
  }
  # $1: name, $2: "<state> <tries>"
  stands() {
    [ "$(remove_in_database "SELECT state || ' ' || check_tries FROM core.incoming_file WHERE id = '$1'")" = "$2" ]
  }
  check "a file waits for its scan" arrived "$good" "$size"
  says_so() { box grep -q "The check of files didn't start" /var/log/filesacross/server.log; }
  WAIT=60 check "a check that can't begin is an error of the server" wait_until says_so
  WAIT=10 check "and costs the file no try" wait_until stands "$good" "CHECKING 0"
  box systemctl stop filesacross.service
  change_check
  # Five minutes later.
  remove_in_database "UPDATE core.incoming_file SET next_check = now() WHERE id = '$good'"
  box touch /run/invented/incoming-slow
  box systemctl start filesacross.service
  WAIT=40 check "the server has it fetched after the scan" wait_until box test -e "/var/lib/filesacross-check/$good"
  box systemctl stop filesacross.service
  check "an ordered stop in the middle costs the file no try" stands "$good" "CHECKING 0"
  check_not "and nothing goes on without the server" is_running filesacross-fetch
  check "and leaves nothing" nothing_is_left
  box rm /run/invented/incoming-slow
  check "it was still taken by the server before" test "$(remove_in_database \
    "SELECT taken_until > now() + interval '5 minutes' FROM core.incoming_file WHERE id = '$good'")" = t
  box systemctl start filesacross.service
  WAIT=90 check "after the start it has its turn at once" wait_until stands "$good" "NEEDS_CONFIRMATION 1"
  check "nothing is left on the disk" nothing_is_left
  check "the next one waits, too" arrived "$bad" "$bad_size"
  refused() {
    [ "$(remove_in_database "SELECT why FROM core.refused_file WHERE id = '$bad'")" = NOT_SCANNABLE ]
  }
  WAIT=60 check "it is refused" wait_until refused
  gone() { ! box test -e "/run/invented/incoming/$bad"; }
  WAIT=60 check "and deleted from the store" wait_until gone
  docker exec -i "$BOX" python3 -I - bomb "/run/invented/incoming/$trap" <infra/tests/server/invented-files.py
  check "a ZIP that wants to fill the disk waits, too" arrived "$trap" \
    "$(box stat -c %s "/run/invented/incoming/$trap")" zip
  WAIT=60 check "it is being unpacked" wait_until unpacks
  serves_meanwhile() { server_answers && unpacks; }
  check "and the server answers everybody meanwhile" serves_meanwhile
  too_much() {
    [ "$(remove_in_database "SELECT why FROM core.refused_file WHERE id = '$trap'")" = TOO_MUCH ]
  }
  # As long as CHECK_TIME lets a check take, and a little more: on a slow disk 2 GB need more than a minute.
  local since=$SECONDS
  WAIT=330 check "it is refused, too" wait_until too_much
  say "        after $((SECONDS - since)) seconds; left of it: $(remove_in_database "SELECT state || ', tries ' || check_tries ||
    ', next ' || COALESCE(next_check::text, '-') || ', now ' || now() FROM core.incoming_file WHERE id = '$trap'")"
  check "the results are removed" test -z "$(box cat /run/invented/scans)"
  # The server dies between the fetch and the check, or anywhere else.
  box sh -c 'echo invented >/var/lib/filesacross-check/left'
  box systemctl kill --signal=KILL filesacross.service
  WAIT=15 check "nothing is left after the server died" wait_until nothing_is_left
  WAIT=90 check "and it runs again" wait_until server_answers
  check_not "no file, name, tag or virus is in the log" sh -c \
    "docker exec '$BOX' sh -c \"{ journalctl --no-pager; cat /var/log/filesacross/*; } |
      grep -E 'Invented.xml|Invented.zip|Invented-Threat|invented-scans|<record>|DOCTYPE|Zebedee|Quillfeather|Marigold|$person'\""
  check_not "nor is a name in the logs of the programs" sh -c \
    "docker exec '$BOX' journalctl --no-pager -t scan-one -t fetch-one -t check-one | grep -E '$good|$bad|$trap'"

  say "" "The log outside the database"
  check "only the server can add to it" box sh -c \
    '[ "$(stat -c "%U %a" /run/filesacross-log.sock)" = "filesacross 600" ]'
  box sed 's/filesacross-files/filesacross-log/' /tmp/ask-files.py >"$work/ask-log.py"
  docker exec -i "$BOX" sh -c 'cat >/tmp/ask-log.py' <"$work/ask-log.py"
  log_one() { docker exec -i --user filesacross "$BOX" python3 -I /tmp/ask-log.py; }
  local line=0190c1a0-0000-4000-8000-0000000000e1 one=0190c1a0-0000-7000-8000-0000000000e2
  local about="$form $form - 2026-12-24T01:00:00.123456Z"
  local entry="1 $line 9 $one REQUEST_WITHDRAWN $about"
  check "an entry goes to the store, through the narrow way and the real AWS command" \
    test "$(echo "add $entry" | log_one)" = ok
  check "as one file with its number and its ID" test \
    "$(box cat "/run/invented/changes/$line/$(printf %012d 9)-$one")" = "$entry"
  check "the same again is no failure" test "$(echo "add $entry" | log_one)" = ok
  check "and there is still one" test "$(box find /run/invented/changes -type f | wc -l | tr -d ' ')" = 1
  local stopped="1 $line 10 $one ADDRESS_STOPPED $form $form $line 2026-12-24T01:00:00Z"
  check "an address that was stopped, with its mark" test "$(echo "add $stopped" | log_one)" = ok
  check "as it came" test "$(box cat "/run/invented/changes/$line/$(printf %012d 10)-$one")" = "$stopped"
  local deleted="1 $line 13 $one NOTE_DELETED $about"
  check "a note that was deleted, without a mark" test "$(echo "add $deleted" | log_one)" = ok
  check "as it came too" test "$(box cat "/run/invented/changes/$line/$(printf %012d 13)-$one")" = "$deleted"
  check "one that was replaced" test \
    "$(echo "add 1 $line 11 $one ADDRESS_REPLACED $form $form $line 2026-12-24T01:00:00Z" | log_one)" = ok
  check "and one that was replaced by mistake" test \
    "$(echo "add 1 $line 12 $one ADDRESS_REVERSED $form $form $line 2026-12-24T01:00:00Z" | log_one)" = ok
  check "and one that was confirmed again" test \
    "$(echo "add 1 $line 14 $one ADDRESS_CONFIRMED_AGAIN $form $form $line 2026-12-24T01:00:00Z" | log_one)" = ok
  check "and a request whose time was over" test \
    "$(echo "add 1 $line 15 $one REQUEST_EXPIRED $about" | log_one)" = ok
  check "and a request that was opened again" test \
    "$(echo "add 1 $line 16 $one REQUEST_REOPENED $about" | log_one)" = ok
  check "and files that were confirmed" test \
    "$(echo "add 1 $line 17 $one FILES_CONFIRMED $about" | log_one)" = ok
  check "and files that nobody confirmed" test \
    "$(echo "add 1 $line 18 $one FILES_NOT_COLLECTED $about" | log_one)" = ok
  check "and a file that was blocked, with its mark" test \
    "$(echo "add 1 $line 19 $one FILE_BLOCKED $form $form $line 2026-12-24T01:00:00Z" | log_one)" = ok
  while IFS= read -r question; do
    check "it doesn't know: $question" test "$(echo "$question" | log_one)" = failed
  done <<END

read $entry
remove $entry
END
  # The server tries these no more, and goes on with the next one.
  while IFS= read -r question; do
    check "it refuses for good: $question" test "$(echo "$question" | log_one)" = refused
  done <<END
add
add 2 $line 10 $one REQUEST_WITHDRAWN $about
add 1 ../$line 10 $one REQUEST_WITHDRAWN $about
add 1 $line 0 $one REQUEST_WITHDRAWN $about
add 1 $line -10 $one REQUEST_WITHDRAWN $about
add 1 $line 1234567890123 $one REQUEST_WITHDRAWN $about
add 1 $line 10 $one Invented $about
add 1 $line 10 $one INVENTED $about
add 1 $line 10 $one ADDRESS_STOPPED $about
add 1 $line 10 $one ADDRESS_REPLACED $about
add 1 $line 10 $one ADDRESS_CONFIRMED_AGAIN $about
add 1 $line 10 $one REQUEST_CLOSED $form $form $form 2026-12-24T01:00:00Z
add 1 $line 10 $one REQUEST_EXPIRED $form $form $form 2026-12-24T01:00:00Z
add 1 $line 10 $one REQUEST_REOPENED $form $form $form 2026-12-24T01:00:00Z
add 1 $line 10 $one NOTE_DELETED $form $form $form 2026-12-24T01:00:00Z
add 1 $line 10 $one NOTE_DELETED $about Invented note
add 1 $line 10 $one FILES_CONFIRMED $form $form $form 2026-12-24T01:00:00Z
add 1 $line 10 $one FILES_CONFIRMED $about Invented record.pdf
add 1 $line 10 $one FILES_NOT_COLLECTED $about Invented Patient
add 1 $line 10 $one FILE_BLOCKED $about
add 1 $line 10 $one REQUEST_WITHDRAWN $about Invented Patient
add 1 $line 10 $one REQUEST_WITHDRAWN $form Invented 2026-12-24T01:00:00Z
add 1 $line 10 $one REQUEST_WITHDRAWN $form $form - yesterday
add 1 $line 10 $one REQUEST_WITHDRAWN $about --debug
END
  check "none of these was kept" test "$(box find /run/invented/changes -type f | wc -l | tr -d ' ')" = 11
  box sh -c 'echo "403 AccessDenied" >/run/invented/files-problem'
  check "a store that refuses is a failure" test \
    "$(echo "add 1 $line 13 $one REQUEST_WITHDRAWN $about" | log_one)" = failed
  check "the log of the server gets only the name of the problem" box sh -c \
    'journalctl --no-pager -t log-one | grep -q "Amazon S3 could not add an entry (AccessDenied)"'
  box rm /run/invented/files-problem
  check_not "and never the name of the store" box sh -c 'journalctl --no-pager -t log-one | grep invented-changes'
  # The server itself writes what waits in its database. It looks every few seconds.
  local own=0190c1a0-0000-7000-8000-0000000000e3
  in_database() { box runuser -u postgres -- psql -d filesacross -v ON_ERROR_STOP=1 -XAtqc "$1"; }
  check "an entry waits in the database" in_database "BEGIN;
    SELECT set_config('filesacross.practice', id::text, true) FROM core.practice LIMIT 1;
    INSERT INTO core.outside_entry (id, practice_id, kind, subject_id, happened_at)
    VALUES ('$own', core.current_practice(), 'REQUEST_CLOSED', '$form', '2026-12-24T01:00:00Z');
    COMMIT"
  written() { [ "$(box find /run/invented/changes -name "*-$own" -type f | wc -l | tr -d ' ')" = 1 ]; }
  check "the server adds it to the store" wait_until written
  check "as an entry with its number" box sh -c \
    "grep -qE ' [1-9][0-9]* $own REQUEST_CLOSED [0-9a-f-]{36} $form - 2026-12-24T01:00:00Z\$' /run/invented/changes/*/*-$own"
  gone() { [ "$(in_database "SELECT count(*) FROM core.outside_entry WHERE id = '$own'")" = 0 ]; }
  check "and then it is gone from the database" wait_until gone
  check "nothing of an entry is left" box sh -c '! ls -d /run/filesacross-log-* /run/private/filesacross-log-* 2>/dev/null'

  check "no password is left in /run" box sh -c '[ -z "$(ls -A /run/filesacross)" ]'
  if all_known email password invited joining links keys recovery tokens app_password migration_password; then
    check_not "the emails, password, links, keys, recovery codes, tokens and passwords are on no disk and in no log" sh -c \
      "docker exec '$BOX' sh -c \"journalctl --no-pager | grep -E '$known' ||
        grep -rlE '$known' /etc /opt /var /root /home /usr/local /tmp\""
  fi
  if all_known codes; then
    check_not "nor are the codes in a log" sh -c \
      "docker exec '$BOX' sh -c \"{ journalctl --no-pager; cat /var/log/filesacross/*; } | grep -wE '$known'\""
  fi

  say "" "Many at once"
  # Each from another visitor address, as the web proxy tells it.
  box sh -c 'seq 400 | xargs -P 100 -I{} curl -s -o /dev/null -w "%{http_code}\n" --max-time 60 \
    -H "Host: app.filesacross.com" -H "Origin: https://app.filesacross.com" \
    -H "Content-Type: application/json" -H "X-Forwarded-For: 2001:db8:0:{}::1" \
    --data "{\"email\":\"visitor{}@clinic.example\",\"password\":\"invented\",\"code\":\"1\"}" \
    http://127.0.0.1:18080/api/staff/session' | sort | uniq -c >"$answer"
  check_not "400 sign-ins get only the normal answers" grep -vE '^ *[0-9]+ (403|503)$' "$answer"
  check_not "and none of their questions was dropped" sh -c \
    "docker exec '$BOX' journalctl --no-pager -u filesacross-kms.socket | grep -i 'too many'"
  check "the way to AWS KMS stays open" box systemctl is-active filesacross-kms.socket
  check "and another visitor gets the normal answer" signs_in_with 403 000000
  box sh -c 'seq 400 | xargs -P 100 -I{} runuser -u filesacross -- curl -s --max-time 20 \
    --unix-socket /run/filesacross-kms.sock http://localhost/' >/dev/null 2>&1
  check "the log would show dropped questions" sh -c \
    "docker exec '$BOX' journalctl --no-pager -u filesacross-kms.socket | grep -i 'too many'"
  check "nor do 400 connections close it" box systemctl is-active filesacross-kms.socket
  check "and the next visitor gets the normal answer" wait_until signs_in_with 403 000000

  # Before the server gives up after 8 seconds, so that its places and the connections always match.
  box sh -c 'mkdir /run/systemd/system/filesacross-kms@.service.d &&
    printf "[Service]\nExecStart=\nExecStart=/bin/sleep 60\n" \
      >/run/systemd/system/filesacross-kms@.service.d/slow.conf && systemctl daemon-reload'
  check "a question that takes too long is ended after 7 seconds" box sh -c '
    began=$(date +%s%N)
    runuser -u filesacross -- curl -s --max-time 20 --unix-socket /run/filesacross-kms.sock http://localhost/
    took=$((($(date +%s%N) - began) / 1000000))
    echo "$took ms" && [ "$took" -ge 6000 ] && [ "$took" -lt 8000 ]'
  box sh -c 'rm -r /run/systemd/system/filesacross-kms@.service.d && systemctl daemon-reload'

  box systemctl stop filesacross-kms.socket
  check "without AWS KMS nobody gets in, and it says so" signs_in_with 503 "$(code 0)"
  box systemctl start filesacross-kms.socket

  show_logs
}
# After the private command: reads its link.
check_link() { if new_link; then passed "$1"; else problem "$1"; fi; }

# Four servers at the same time, because each start of the real server takes some seconds.
parts=""
for part in 1 2 3 4; do
  "part_$part" >"$work/part-$part" 2>&1 &
  parts="$parts $!"
done
part=0
for one in $parts; do
  part=$((part + 1))
  wait "$one" || result=1
  cat "$work/part-$part"
done
exit "$result"
