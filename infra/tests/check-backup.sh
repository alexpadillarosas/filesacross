#!/usr/bin/env bash
# Backs up, restores and switches off throwaway servers, with real PostgreSQL and pgBackRest. MinIO
# takes the place of S3 and gives the server exactly the rights in infra/backup.yaml. The networks
# have no way out, so nothing can reach AWS.
#   infra/tests/check-backup.sh <built server>
set -u
cd "$(dirname "$0")/../.." || exit 1
. scripts/lib.sh
. infra/tests/server/lib.sh

SERVER=${1:-server/target/quarkus-app}
NAME="filesacross-backup-check-$$"
BUCKET=filesacross-invented-backups
S3=s3.ap-southeast-2.amazonaws.com
TEXT=InventedPatientZebedee
# What stands in a file that an old practice sent.
RECORD=InventedRecordOfQuincy
# In minutes, for each command on a server. All of this file normally takes two or three.
LIMIT=10
work=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-backup.XXXXXX") || exit 1
result=0

clean_up() {
  trap '' INT TERM
  trap - EXIT
  # shellcheck disable=SC2046
  kill $(jobs -p) 2>/dev/null
  for one in 1a 1b 2 3 1-s3 2-s3 3-s3; do
    docker rm --force --volumes "$NAME-$one"
  done >/dev/null 2>&1
  docker network rm "$NAME-1" "$NAME-2" "$NAME-3" >/dev/null 2>&1
  rm -rf "$work"
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# As in lib.sh, but nothing waits for ever, such as a backup whose changes never arrive. After one
# command took too long, no other backup or restore of that server is tried.
box() {
  local status=0 began=$SECONDS late="$work/late-$BOX"
  if [ -e "$late" ] && [[ "$1" = filesacross-backup || "$1" = filesacross-restore || "$*" = */make-backup* ]]; then
    echo "NOT TRIED, because another command took too long before: $*" >&2
    return 1
  fi
  docker exec "$BOX" timeout --kill-after=10 "${LIMIT}m" "$@" || status=$?
  # Some commands here are stopped earlier on purpose.
  if [ "$status" -ne 0 ] && [ $((SECONDS - began)) -ge $((LIMIT * 60)) ]; then
    touch "$late"
    echo "TOO SLOW: it was stopped after $LIMIT minutes: $*" >&2
  fi
  return "$status"
}

image_of() {
  node -e 'const { parse } = require("yaml");
    const file = require("node:fs").readFileSync("infra/tests/compose.yaml", "utf8");
    console.log(parse(file).services[process.argv[1]].image)' "$1"
}
S3_IMAGE=$(image_of s3) || fail "The images are unknown."

say "Building the package and the server"
A=$(printf '1.0.2-%040d' 2)
mkdir -p "$work/aws/releases" "$work/aws/parameters" "$work/certificates"
scripts/package-release.sh "$A" "$SERVER" "$work/aws/releases" || fail "The package was not built."
app_password=$(random) migration_password=$(random) disposal_password=$(random) backup_passphrase=$(random)
administrator=$(random) server_key=$(random) link_key=$(random 43)
printf '%s\n' STAFF_HOST=app.filesacross.com VISITOR_HOST=secure.filesacross.com \
  RELEASES_BUCKET=invented "BACKUPS_BUCKET=$BUCKET" AWS_REGION=ap-southeast-2 HEALTH_SECONDS=90 \
  RETURN_SECONDS=90 AUTHENTICATOR_KEY=invented-key SENDING_ADDRESS=no-reply@filesacross.com \
  EMAIL_REPORTS=invented-queue EVIDENCE_BUCKET=invented-evidence CHANGES_BUCKET=invented-changes LINK_KEY_VERSION=1 >"$work/settings"
# $1: file, $2: names. Certificates that only the throwaway servers trust.
certificate() {
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 300 -subj /CN=invented \
    -addext "subjectAltName=$2" -keyout "$1.key" -out "$1.crt" 2>/dev/null || fail "No certificate was made."
}
certificate "$work/aws/site" DNS:app.filesacross.com,DNS:secure.filesacross.com
certificate "$work/aws/s3" "DNS:$S3,DNS:*.$S3"
cp "$work/aws/s3.crt" "$work/certificates/public.crt" && cp "$work/aws/s3.key" "$work/certificates/private.key"

# The rights of the server on S3, as in the file for AWS. MinIO doesn't know the ones for the key.
node --input-type=module -e '
  import { template } from "./infra/tests/template.mjs";
  const { PolicyDocument } = template("backup").Resources.BackupRights.Properties;
  PolicyDocument.Statement = PolicyDocument.Statement.filter(({ Sid }) => Sid !== "UseTheKey");
  console.log(JSON.stringify(PolicyDocument).replace(/GetAtt:Backups\.Arn|Sub:\$\{Backups\.Arn\}/g,
    "arn:aws:s3:::" + process.argv[1]));' "$BUCKET" >"$work/rights.json" || fail "The rights can't be read."
chmod -R go+rX "$work"

build_server_image

# MinIO's own command, as its administrator ("root") or with the access that the server has ("server").
# Not with the name of S3: it would then look for the real one.
s3() {
  docker exec -e "MC_HOST_root=https://administrator:$administrator@localhost" \
    -e "MC_HOST_server=https://${server_access:-none:none}@localhost" "$STORE" mc --insecure "$@"
}
store_answers() { s3 ls root >/dev/null 2>&1; }

# $1: number. A network with an invented S3, and short-lived access for its servers.
start_cloud() {
  NETWORK="$NAME-$1" STORE="$NAME-$1-s3" answer="$work/answer-$1"
  local token
  docker network create --internal "$NETWORK" >/dev/null &&
    docker run --detach --name "$STORE" --network "$NETWORK" --network-alias "$S3" \
      --network-alias "$BUCKET.$S3" --user 0 --volume /store \
      --volume "$work/certificates:/certificates:ro" --volume "$work/rights.json:/rights.json:ro" \
      --env MINIO_ROOT_USER=administrator --env "MINIO_ROOT_PASSWORD=$administrator" \
      --env "MINIO_DOMAIN=$S3" --env MINIO_REGION=ap-southeast-2 --entrypoint minio "$S3_IMAGE" \
      server /store --address :443 --certs-dir /certificates >/dev/null || fail "The invented S3 did not start."
  wait_until store_answers || fail "The invented S3 doesn't answer."
  { s3 mb "root/$BUCKET" && s3 version enable "root/$BUCKET" &&
    s3 admin user add root server "$server_key" && s3 admin policy create root rights /rights.json &&
    s3 admin policy attach root rights --user server; } >"$answer" 2>&1 ||
    fail "The invented S3 was not prepared." "$(cat "$answer")"
  # Short-lived access, as AWS gives it to a server.
  token=$(docker exec "$STORE" curl --silent --insecure --aws-sigv4 aws:amz:ap-southeast-2:sts \
    --user "server:$server_key" "https://$S3/" \
    --data 'Action=AssumeRole&Version=2011-06-15&DurationSeconds=43200')
  part_of() { sed -n "s:.*<$1>\([^<]*\)</$1>.*:\1:p" <<<"$token"; }
  server_access="$(part_of AccessKeyId):$(part_of SecretAccessKey):$(part_of SessionToken)"
  printf '{"Code":"Success","AccessKeyId":"%s","SecretAccessKey":"%s","Token":"%s","Expiration":"%s"}' \
    "$(part_of AccessKeyId)" "$(part_of SecretAccessKey)" "$(part_of SessionToken)" \
    "$(part_of Expiration)" >"$work/access-$1.json"
  [ -n "$(part_of SessionToken)" ] || fail "The invented S3 gave no access." "$token"
}
start_backed_up_server() {
  start_server "$1"
  cat "$work/access-${1%[ab]}.json" >"$parameters/access.json"
  box sh -c 'cp /aws/s3.crt /etc/pki/ca-trust/source/anchors/ && update-ca-trust'
}

sql() { box runuser -u postgres -- psql -d filesacross -XAtqc "SET client_min_messages = warning; $1"; }
add_people() {
  sql "CREATE TABLE IF NOT EXISTS people (id int PRIMARY KEY, name text, number float);
    INSERT INTO people SELECT one, '$TEXT' || one, random() FROM generate_series($1, $2) one"
}
# The number of rows and one checksum over all of them.
content() { sql "SELECT count(*), md5(string_agg(people::text, ',' ORDER BY id)) FROM people"; }
# The file with the newest change, and whether it reached the backups.
changes_file() { sql "SELECT pg_walfile_name(pg_current_wal_insert_lsn())"; }
arrived() { [[ $(sql "SELECT last_archived_wal >= '$1' FROM pg_stat_archiver" 2>/dev/null) == t ]]; }
send_changes() {
  local file
  file=$(changes_file)
  sql "SELECT pg_switch_wal()" >/dev/null
  WAIT=100 wait_until arrived "$file" || problem "the changes did not reach the backups"
}
# $1: MiB. The same setting is read by pgBackRest and by archive-one.
waiting_limit() {
  box sed -i "s/^archive-push-queue-max=.*/archive-push-queue-max=$1MiB/" /etc/pgbackrest/pgbackrest.conf
}
# More files of changes than a limit of 2 MiB lets wait, then: were some given up?
fill_up() {
  local one
  for one in 1 2 3 4 5 6; do
    sql "CREATE TABLE filled_${1}_$one (id int); SELECT pg_switch_wal()" >/dev/null
  done
  gave_up() { [ "$(box journalctl --no-pager | grep -c 'GIVEN UP: 0')" -ge "$1" ] &&
    [ "$(box sh -c 'ls /data/postgresql/pg_wal/archive_status | grep -c ready$')" -le 2 ]; }
  wait_until gave_up 4
}
moment() { box date '+%F %T %z'; }
stop_all() { box systemctl stop caddy filesacross postgresql; }
# $1: what is tried, $2: what the command must say, then the command
refuses() {
  local name=$1 words=$2
  shift 2
  if box "$@" >"$answer" 2>&1; then problem "$name: it was accepted"; else says "$name" "$words"; fi
}
same() { # $1: what, $2: expected, $3: found
  if [ -n "$2" ] && [ "$2" = "$3" ]; then passed "$1"; else problem "$1: expected $2, found $3"; fi
}
# How many full copies and differences there are.
kinds() { box filesacross-backup --list 2>/dev/null | grep -cE "^ +$1 backup:"; }

part_1() {
  say "" "Backups"
  start_cloud 1
  start_backed_up_server 1a
  add_people 1 3000
  check "the units have no mistakes" box systemd-analyze verify \
    /etc/systemd/system/filesacross-archive.socket /etc/systemd/system/filesacross-archive@.service \
    /etc/systemd/system/filesacross-backup.timer /etc/systemd/system/filesacross-backup.service
  check "the first backup" box filesacross-backup
  add_people 3001 4000
  check "the second one" box filesacross-backup
  same "a full copy first, then only the changes" "1 1" "$(kinds full) $(kinds diff)"
  # $1: how many days later. Only the clock that make-backup compares with is another one.
  days_later() {
    box sh -c 'mkdir -p /root/fake &&
      printf "#!/bin/sh\n[ \"\$*\" = +%%s ] && exec /usr/bin/date -d \"+%s days\" +%%s\nexec /usr/bin/date \"\$@\"\n" "$1" >/root/fake/date &&
      chmod +x /root/fake/date && PATH=/root/fake:$PATH /usr/local/lib/filesacross/make-backup' - "$1"
  }
  days_later 6 >"$answer" 2>&1
  says "after 6 days, still only the changes" "BACKED UP (diff)"
  same "it is planned for every night" "enabled active yes" "$(box sh -c 'echo $(systemctl is-enabled filesacross-backup.timer) \
    $(systemctl is-active filesacross-backup.timer) $(systemctl show -p Persistent --value filesacross-backup.timer)')"
  check "the weekly update waits for it" box sh -c \
    'systemctl show -p After --value filesacross-updates.service | grep -w filesacross-backup.service'

  # A file that is being checked while backups are made.
  box sh -c 'mkdir -p /var/lib/filesacross-check && echo "$1" >/var/lib/filesacross-check/file' - "$RECORD"

  say "" "Deleted rows"
  gone=ZZDeletedPatientQuill
  in_files() { box runuser -u postgres -- psql -Xqc CHECKPOINT && box grep -rqa "$gone" /data/postgresql/base; }
  sql "INSERT INTO people SELECT one, '$gone' || one, 1 FROM generate_series(9001, 9400) one; ANALYZE people"
  sql "DELETE FROM people WHERE id > 9000"
  box runuser -u postgres -- vacuumdb --quiet --table people filesacross
  sql "CREATE TABLE emptied (name text); INSERT INTO emptied SELECT '$gone' || (one % 5) FROM generate_series(1, 500) one;
    ANALYZE emptied; DELETE FROM emptied"
  check "their text stays in the files of the database" in_files
  days_later 7 >"$answer" 2>&1
  says "after a week, a new full copy" "BACKED UP (full)"
  check_not "and the text is gone, also what was kept about a table that is empty now" in_files
  same "the other tables have new samples" t "$(sql "SELECT count(*) > 0 FROM pg_stats WHERE tablename = 'people'")"
  box grep -rqa "$TEXT" /data/postgresql/base || problem "the search finds nothing at all"
  sql "BEGIN; LOCK TABLE people IN ACCESS SHARE MODE; SELECT pg_sleep(60)" >/dev/null 2>&1 &
  is_locked() { [ "$(sql "SELECT count(*) FROM pg_stat_activity WHERE wait_event = 'PgSleep'")" = 1 ]; }
  wait_until is_locked
  box touch /data/filesacross/full-backup-needed
  refuses "a table that is in use can't be written again, but there is a backup" "BACKED UP, but" filesacross-backup
  sql "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE wait_event = 'PgSleep'" >/dev/null
  check "the next one" box filesacross-backup
  check_not "is a full copy again, and then all is done" box test -e /data/filesacross/full-backup-needed
  same "so these are the full copies" 4 "$(kinds full)"

  # These are in no backup, only in the changes that are sent all the time.
  add_people 4001 5000
  sql "UPDATE people SET number = 0 WHERE id < 100; DELETE FROM people WHERE id BETWEEN 200 AND 300; CHECKPOINT"
  send_changes
  sql "UPDATE people SET number = 1 WHERE id = 1"
  newest=$(changes_file)
  send_changes
  expected=$(content)

  say "" "What is in the store"
  docker exec "$STORE" sh -c 'mkdir /copy /control && echo "$1" >/control/text && echo "$2" >/control/record' - \
    "$TEXT" "$RECORD"
  s3 cp --recursive --quiet "root/$BUCKET/" /copy/ >/dev/null
  check "the invented text is in the database's own files" box grep -rqa "$TEXT" /data/postgresql/base
  # The text beside them must be found, or the search itself doesn't work.
  same "and nowhere in the backups" /control/text \
    "$(docker exec "$STORE" grep -rlaE "$TEXT|people|filesacross_app" /copy /control 2>&1)"
  # Only while it is checked, a file that was sent is on this server at all.
  check "a file that was sent is on the server" box grep -q "$RECORD" /var/lib/filesacross-check/file
  same "what stands in a file that was sent is nowhere in them either" /control/record \
    "$(docker exec "$STORE" grep -rla "$RECORD" /copy /control 2>&1)"
  check "every file there is encrypted" docker exec "$STORE" bash -c '
    files=$(find /copy -type f) && [ "$(wc -l <<<"$files")" -ge 10 ] || exit 1
    while read -r file; do
      [ "$(head -c 8 "$file" | tr -d "\0")" = Salted__ ] || { echo "$file"; bad=yes; }
    done <<<"$files"
    [ -z "${bad:-}" ]'
  places_of() {
    box sh -c 'journalctl --no-pager | grep -q "$1" && echo log
      grep -rlsF --exclude-dir=journal "$1" /etc /opt /var /data /root /run /usr/local /tmp
      echo searched' - "$1" 2>&1 | xargs
  }
  box sh -c 'echo InventedControlWord >/var/tmp/control; echo InventedControlWord | systemd-cat; journalctl --sync'
  same "a word on a disk and in the log is found" "log /var/tmp/control searched" "$(places_of InventedControlWord)"
  same "the passphrase is on no disk and in no log" searched "$(places_of "$backup_passphrase")"

  say "" "What the server may do in the store"
  versions() { s3 ls --recursive --versions "$1/$BUCKET/"; }
  one=database/backup/filesacross/backup.info
  check "it can read" s3 cat "server/$BUCKET/$one"
  check "it can delete, which only hides" s3 rm "server/$BUCKET/$one"
  check_not "then it is hidden" s3 cat "server/$BUCKET/$one"
  version=$(versions root | grep "$one\$" | grep ' PUT ' | head -n 1 | grep -oE '[0-9a-f-]{36}')
  marker=$(versions root | grep "$one\$" | grep ' DEL ' | head -n 1 | grep -oE '[0-9a-f-]{36}')
  [ -n "$version" ] && [ -n "$marker" ] || problem "the older versions were not found"
  refused() { "$@" 2>&1 | tee /dev/stderr | grep -qi 'access denied'; }
  check "it can't delete a version for good" refused s3 rm --version-id "$version" "server/$BUCKET/$one"
  check "the version is still there" s3 cat --version-id "$version" "server/$BUCKET/$one"
  check "it can't change the rules that delete" refused s3 ilm rule add --expire-days 1 "server/$BUCKET"
  check "it can't stop keeping versions" refused s3 version suspend "server/$BUCKET"
  check "it can't open the store to others" refused s3 anonymous set public "server/$BUCKET"
  check "it can't delete the store" refused s3 rb --force "server/$BUCKET"
  check "the administrator brings it back" s3 rm --version-id "$marker" "root/$BUCKET/$one"

  say "" "The server and its disk are lost"
  docker rm --force --volumes "$BOX" >/dev/null
  start_backed_up_server 1b
  add_people 1 5
  other=$(content)
  before=$(versions root)
  # It starts a backup, which must fail.
  check "the set-up goes on with the backups of another database" box /setup/setup.sh backup
  first_failed() { [ "$(box systemctl show -p ActiveState --value filesacross-backup.service)" = failed ]; }
  check "although that first backup fails" wait_until first_failed
  refuses "an empty new database doesn't mix with the backups" "FAILED" filesacross-backup
  same "and changes nothing in them" "$before" "$(versions root)"
  refuses "a running database is never overwritten" "postgresql is running, and nothing" filesacross-restore
  stop_all
  box runuser -u postgres -- pg_ctl start -D /data/postgresql -s -l /tmp/log >/dev/null 2>&1
  refuses "nor one that was started by hand" "running, and nothing was changed" filesacross-restore
  box runuser -u postgres -- pg_ctl stop -D /data/postgresql -s
  files() { box sh -c 'cd /data && find . -type f | sort | xargs -d "\n" sha256sum | sha256sum'; }
  before=$(files)
  random >"$parameters/backup-passphrase"
  refuses "a wrong passphrase" "a wrong passphrase, no backup, or no connection" filesacross-restore
  same "overwrites nothing" "$before" "$(files)"
  printf '%s\n' "$backup_passphrase" >"$parameters/backup-passphrase"
  check_not "a restore that is cut off" box timeout --signal TERM 2 filesacross-restore
  same "overwrites nothing either, and leaves nothing" "$before" "$(files)"

  # Holds the restore when it asks for the last changes. All before them are there already.
  docker exec -i "$BOX" sh -c 'cd /usr/local/bin && mv pgbackrest pgbackrest.real && cat >pgbackrest && chmod 755 pgbackrest' <<END
#!/bin/sh
case "\$*" in *"archive-get $newest"*) touch /tmp/held; until [ -e /tmp/go ]; do sleep 0.1; done ;; esac
exec /usr/local/bin/pgbackrest.real "\$@"
END
  box filesacross-restore >"$answer" 2>&1 &
  restore=$!
  check "a restore is under way" wait_until box test -e /tmp/held
  check "and could end here, as far as PostgreSQL knows" box sh -c \
    'grep "consistent recovery state reached" /run/filesacross-restore.*/log'
  check_not "no backup is planned meanwhile" box systemctl is-active filesacross-backup.timer
  check_not "nor can one start" box systemctl start filesacross-backup.service
  check_not "or start the old database" box systemctl is-active postgresql
  docker network disconnect "$NETWORK" "$STORE"
  box touch /tmp/go
  if wait "$restore"; then problem "changes that can't be read were left out"; fi
  box tail -n 1 /var/log/filesacross/release.log >"$answer"
  says "changes that can't be read are noticed" "not every change could be read"
  same "nothing was changed" "$before" "$(files)"
  check "backups are planned again" box systemctl is-active filesacross-backup.timer
  docker network connect --alias "$S3" --alias "$BUCKET.$S3" "$NETWORK" "$STORE"
  box mv /usr/local/bin/pgbackrest.real /usr/local/bin/pgbackrest

  check "the right one restores" box filesacross-restore
  same "every row is as it was last" "$expected" "$(content)"
  [ "$expected" != "$other" ] || problem "the comparison proves nothing"
  # Every file in the store is encrypted, so only what comes out of a backup shows what is in it.
  check "the invented text is in what was restored" box grep -rqa "$TEXT" /data/postgresql
  same "but not what stands in a file that was sent" searched \
    "$(box sh -c 'grep -rla "$1" /data; echo searched' - "$RECORD" 2>&1 | xargs)"
  refuses "no backup before it is opened" "FAILED" filesacross-backup
  check "it can be opened" box filesacross-restore --open
  same "with a new full copy" 5 "$(kinds full)"
  check_not "nothing is left of the database before" box sh -c 'ls -d /data/postgresql.*'
  show_logs
}

part_2() {
  say "" "One moment"
  start_cloud 2
  start_backed_up_server 2
  add_people 1 1000
  check "a backup" box filesacross-backup
  add_people 1001 2000
  expected=$(content)
  sleep 2
  good=$(moment)
  sleep 2
  sql "DELETE FROM people WHERE id = 7"
  add_people 2001 2100
  later=$(content)
  sleep 1
  before_restore=$(moment)
  sleep 1
  sql "CREATE TABLE much_later (id int)"
  send_changes
  stop_all
  original() { box test -e "/data/postgresql$1/original"; }
  box runuser -u postgres -- touch /data/postgresql/original
  sleep 1
  refuses "a moment after the last change" "nothing was changed after that moment" \
    filesacross-restore --to "$(moment)"
  for bad in "" "yesterday" "2026-12-24" "2026-12-24 10:00:00" "2999-01-01 10:00:00 +0000" "$good; reboot"; do
    refuses "not a moment: $bad" "not a moment" filesacross-restore --to "$bad"
  done
  refuses "a moment before the first backup" "is unchanged" filesacross-restore --to "2026-01-01 10:00:00 +0000"
  # As in infra/README.md, for a restore that takes long.
  box systemd-run --unit=filesacross-restore --collect filesacross-restore --to "$good" >"$answer" 2>&1
  has_ended() { ! box systemctl is-active filesacross-restore.service >/dev/null; }
  wait_until has_ended
  box tail -n 1 /var/log/filesacross/release.log >"$answer"
  says "to the moment before a row was deleted, without a session" "RESTORED"
  same "the row is back, and nothing later is there" "$expected" "$(content)"
  check "the database from before is kept" original .before-restore
  box systemctl stop postgresql
  docker exec -i "$BOX" sh -c 'mkdir -p /root/fake && cat >/root/fake/mv && chmod 755 /root/fake/mv' <<'END'
#!/bin/sh
case "$*" in "-T /data/postgresql.restoring "*) exit 1 ;; esac
exec /usr/bin/mv "$@"
END
  refuses "a restore that can't be put in place" "the one from before is back" \
    sh -c 'PATH=/root/fake:$PATH filesacross-restore'
  check "the database from before is really back" original ""
  check "and the restored one isn't lost" box test -e /data/postgresql.restoring/PG_VERSION
  refuses "it can't be opened as a restored one" "Run the restore again" filesacross-restore --open
  check "another moment instead" box filesacross-restore --to "$before_restore"
  same "it is as it was then" "$later" "$(content)"
  box systemctl stop postgresql
  check "back to the first moment" box filesacross-restore --to "$good"
  check "still the database from before all of them is kept" original .before-restore
  waiting_limit 2
  check "while it is closed, waiting changes don't fill the disk" fill_up closed
  waiting_limit 5120
  check "opened" box filesacross-restore --open
  add_people 5001 5100
  after_open=$(content)
  send_changes

  say "" "After an earlier restore"
  stop_all
  check "as it was last" box filesacross-restore
  same "it has the changes since then" "$after_open" "$(content)"
  box systemctl stop postgresql
  check "what the earlier restore left out" box filesacross-restore --timeline 1 --to "$before_restore"
  same "is still there" "$later" "$(content)"
  docker exec -i "$BOX" sh -c 'cat >/root/fake/systemctl && chmod 755 /root/fake/systemctl' <<'END'
#!/bin/sh
[ "$*" != "restart filesacross.service caddy.service" ] || exit 1
exec /usr/bin/systemctl "$@"
END
  refuses "opened again, and services that don't start are reported" "the services don't start" \
    sh -c 'PATH=/root/fake:$PATH filesacross-restore --open'
  says "but it still has its first backup" "it has its first backup"

  say "" "Somebody deletes every backup with the server's access"
  sleep 2
  good=$(moment)
  sleep 2
  s3 rm --recursive --force "server/$BUCKET/" >"$answer" 2>&1 || problem "they were not deleted"
  stop_all
  refuses "nothing is found" "no backup" filesacross-restore
  check "but the store still has them" box filesacross-restore --backups-as-of "$good"
  same "every row is there" "$later" "$(content)"
  # Later the rules of S3 remove the old versions. Done here by hand, because MinIO, unlike S3, shows
  # folders in which everything is deleted, and pgBackRest begins only in an empty store.
  s3 rm --recursive --versions --force "root/$BUCKET/" >"$answer" 2>&1 || problem "the versions were not removed"
  check "and new backups begin" box filesacross-restore --open
  show_logs
}

part_3() {
  say "" "The store can't be reached"
  start_cloud 3
  start_backed_up_server 3
  add_certificates
  add_people 1 100
  before_release=$(content)
  check "a backup before the first release" box filesacross-backup
  sleep 1
  moment_before_release=$(moment)
  sleep 1
  check "a release" install_release "$A"
  serves() { [ "$(version_of app.filesacross.com staff)" = "$A" ] &&
    [ "$(version_of secure.filesacross.com visitor)" = "$A" ] && box systemctl -q is-active caddy; }
  add_people 101 1000
  check "a backup" box filesacross-backup
  docker network disconnect "$NETWORK" "$STORE"
  refuses "a backup without the store" "FAILED: no backup" filesacross-backup
  check "the database keeps running" add_people 1001 1100
  check "the site too" serves
  check "the log says it" box grep -q "backup: FAILED" /var/log/filesacross/release.log
  refuses "the server isn't switched off without a backup" "the server stays on" filesacross-switch off
  is_off() { [ "$(docker inspect --format '{{.State.Running}}' "$BOX")" = false ]; }
  box filesacross-switch off --without-backup >"$answer" 2>&1
  says "except on purpose" "SWITCHED OFF"
  WAIT=60 wait_until is_off || problem "the server still runs"
  docker start "$BOX" >/dev/null && wait_until systemd_runs
  check "and it is on again" box filesacross-switch on
  waiting=$(changes_file)
  sql "SELECT pg_switch_wal()" >/dev/null
  check_not "the changes wait" arrived "$waiting"
  docker network connect --alias "$S3" --alias "$BUCKET.$S3" "$NETWORK" "$STORE"
  check "it goes on when the store is back" box filesacross-backup
  check "the changes arrived" arrived "$waiting"

  say "" "How much can be lost"
  add_people 1101 1200
  started=$SECONDS
  newest=$(changes_file)
  WAIT=90 check "a change arrives by itself" wait_until arrived "$newest"
  say "        after $((SECONDS - started)) seconds"

  say "" "Who can reach the store"
  asks_from() {
    box sh -c 'echo $$ >"/sys/fs/cgroup/system.slice/$1/cgroup.procs" &&
      grep -q "/$1\$" /proc/self/cgroup && echo inside &&
      { curl -s -o /dev/null --max-time 3 "$2" && echo reached || echo blocked; }' - "$1" "https://$S3/" | xargs
  }
  check "the server itself" box curl -s -o /dev/null --max-time 3 "https://$S3/"
  same "not the Java server" "inside blocked" "$(asks_from filesacross.service)"
  same "not PostgreSQL" "inside blocked" "$(asks_from postgresql.service)"
  hand_over() { box runuser -u "$1" -- curl -s -f --unix-socket /run/filesacross-pgbackrest.sock "http://localhost/$2"; }
  check_not "the Java server can't hand anything over" hand_over filesacross "$newest"
  check "PostgreSQL can, also twice" hand_over postgres "$newest"
  check_not "but only a file of changes" hand_over postgres "../postgresql.conf"

  say "" "Switched off and on"
  # Without a backup of its own, so only the last changes can hold this row.
  add_people 1201 1201
  newest=$(changes_file)
  expected=$(content)
  docker stop -t 60 "$BOX" >/dev/null
  s3 ls --recursive "root/$BUCKET/" >"$answer" 2>&1
  says "the last changes are sent while the server stops" "$newest"
  docker start "$BOX" >/dev/null && wait_until systemd_runs
  WAIT=120 wait_until serves
  same "the data is unchanged" "$expected" "$(content)"
  box filesacross-switch off >"$answer" 2>&1
  says "it can be switched off" "SWITCHED OFF"
  WAIT=60 wait_until is_off || problem "the server still runs"
  docker start "$BOX" >/dev/null && wait_until systemd_runs
  check "it is on again, with the same release" box filesacross-switch on
  same "the data is unchanged again" "$expected" "$(content)"
  check "both sites run" serves
  database=$(box runuser -u postgres -- psql -XAtc "SELECT system_identifier FROM pg_control_system()")
  # $1: version, $2: database, as if they were there before
  note() { box sh -c 'printf "%s\n" "$1" "$2" >/data/filesacross/switched-off' - "$1" "$2"; }
  note "$(printf '1.0.1-%040d' 1)" "$database"
  refuses "another release is noticed" "and now it is $A" filesacross-switch on
  note "$A" 7000000000000000001
  refuses "another database too" "not the same database" filesacross-switch on
  check "but only once" box filesacross-switch on

  say "" "Without the passphrase"
  : >"$parameters/backup-passphrase"
  waiting_limit 2
  check "waiting changes don't fill the disk" fill_up unreadable
  waiting_limit 5120
  printf '%s\n' "$backup_passphrase" >"$parameters/backup-passphrase"

  say "" "A restored server stays closed"
  stop_all
  random >"$parameters/migration-db-password"
  check "restored to before the first release" box filesacross-restore --to "$moment_before_release"
  has_structure() { [ -n "$(sql "SELECT to_regclass('migrations.flyway_schema_history')")" ]; }
  check_not "the structure of the release isn't there" has_structure
  box systemctl start filesacross caddy
  box sh -c 'systemctl is-active filesacross caddy' >"$answer"
  check_not "no jobs, email or visitors" grep -qx active "$answer"
  if install_release "$A"; then problem "a release was accepted"; else says "no release either" "still closed"; fi
  docker restart -t 60 "$BOX" >/dev/null && wait_until systemd_runs
  check "the database runs after a restart" box filesacross-switch on
  says "and the rest is still closed" "closed until"
  box sh -c 'systemctl is-active filesacross caddy' >"$answer"
  check_not "also the services" grep -qx active "$answer"
  check "opened" box filesacross-restore --open
  WAIT=120 check "both sites run again" wait_until serves
  same "with every row" "$before_release" "$(content)"
  check "the structure of the release is there" has_structure
  check "the replaced password works" box env "PGPASSWORD=$(cat "$parameters/migration-db-password")" \
    psql -h 127.0.0.1 -U filesacross_migrator -d filesacross -XAtc 'SELECT 1'

  say "" "The search of the Directory"
  sql "INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
    VALUES (gen_random_uuid(), 'Harbour Medical', 'Nowra', 'NSW', '0255501234', 'https://harbour.example', false)"
  # With the extension and the index of the restored files.
  misspelt() {
    sql "SET enable_seqscan = off; SELECT name FROM transfers.directory_entry
      WHERE 'harbor' OPERATOR(transfers.<%) search_words"
  }
  same "finds a misspelt name" "Harbour Medical" "$(misspelt)"
  check "a backup of it" box filesacross-backup
  stop_all
  check "restored" box filesacross-restore
  # What waited keeps its old line, and what comes next begins a new one.
  line_now() { sql "SELECT line_id || ' ' || last_number FROM core.outside_counter"; }
  sql "UPDATE core.outside_counter SET last_number = 7"
  line=$(line_now)
  check "opened again" box filesacross-restore --open
  check_not "the log of changes goes on in the old line" grep -q "^${line% *} " <<<"$(line_now)"
  same "the new line begins with its first number" 0 "$(line_now | cut -d' ' -f2)"
  same "it finds the same afterwards" "Harbour Medical" "$(misspelt)"
  show_logs
}

parts=""
for part in ${PARTS:-1 2 3}; do
  "part_$part" >"$work/part-$part" 2>&1 &
  parts="$parts $part:$!"
done
for one in $parts; do
  wait "${one#*:}" || result=1
  cat "$work/part-${one%:*}"
done
exit "$result"
