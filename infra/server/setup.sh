#!/usr/bin/env bash
# Prepares a new Amazon Linux 2023 server. infra/server.yaml runs "setup.sh all" at the first start,
# after writing /etc/filesacross/settings. Every step is safe to run again.
# The programs come from packages.sh.
#   disk       the database disk: formatted only when it is completely empty
#   configure  users, services and the database
set -euo pipefail
cd "$(dirname "$0")"

SETTINGS=/etc/filesacross/settings
DATA=/data
PROGRAMS=/usr/local/lib/filesacross

say() { echo "setup: $*"; }

# $1: a device. Formats it only when nothing at all is on it. When that can't be told, it stops.
format_if_empty() {
  local result=0
  blkid --probe "$1" >/dev/null || result=$?
  case $result in
    0) say "the disk already holds data, which stays as it is" ;;
    2) say "formatting the empty disk"; mkfs.xfs -q "$1" ;;
    *) say "can't tell what is on $1" >&2; return 1 ;;
  esac
}

disk() {
  # shellcheck source=/dev/null
  . "$SETTINGS"
  local device="/dev/disk/by-id/nvme-Amazon_Elastic_Block_Store_${DATA_VOLUME_ID/-/}" waited=0
  # AWS connects the disk only after the server has started.
  until [ -e "$device" ]; do
    waited=$((waited + 1))
    [ "$waited" -le 120 ] || { say "the database disk was not connected" >&2; return 1; }
    sleep 5
  done
  format_if_empty "$device"
  mkdir -p "$DATA"
  # nofail: without the disk the server still starts, so that it can be repaired. PostgreSQL doesn't.
  local uuid
  uuid=$(blkid --probe -s UUID -o value "$device")
  [ -n "$uuid" ] || { say "the database disk has no name" >&2; return 1; }
  grep -q " $DATA " /etc/fstab ||
    echo "UUID=$uuid $DATA xfs defaults,noatime,nofail 0 2" >>/etc/fstab
  systemctl daemon-reload
  mountpoint -q "$DATA" || mount "$DATA"
  # Uses all of a disk that was made larger.
  xfs_growfs "$DATA" >/dev/null
}

configure() {
  mountpoint -q "$DATA" || { say "the database disk is not mounted" >&2; return 1; }

  say "users and folders"
  local user
  for user in filesacross filesacross-migrate caddy; do
    id "$user" >/dev/null 2>&1 ||
      useradd --system --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin "$user"
  done
  install -d -m 0755 /opt/filesacross /opt/filesacross/releases "$PROGRAMS"
  install -d -m 0700 /var/log/filesacross

  say "programs and services"
  install -m 0755 bin/run-java bin/secret bin/return-unconfirmed bin/weekly-updates "$PROGRAMS/"
  install -m 0755 bin/filesacross-release /usr/local/sbin/filesacross-release
  install -m 0644 units/*.service units/*.timer /etc/systemd/system/
  install -D -m 0644 units/postgresql.conf /etc/systemd/system/postgresql.service.d/filesacross.conf
  install -D -m 0644 units/logrotate-timer.conf /etc/systemd/system/logrotate.timer.d/filesacross.conf
  install -m 0644 etc/postgresql.conf etc/pg_hba.conf /etc/filesacross/
  install -m 0644 etc/zram-generator.conf /etc/systemd/zram-generator.conf
  install -D -m 0644 etc/journald.conf /etc/systemd/journald.conf.d/filesacross.conf
  install -m 0644 etc/logrotate /etc/logrotate.d/filesacross
  install -m 0644 etc/cloudwatch-agent.json /etc/filesacross/cloudwatch-agent.json
  systemctl daemon-reload

  if [ ! -e "$DATA/postgresql/PG_VERSION" ]; then
    say "creating the database"
    install -d -m 0700 -o postgres -g postgres "$DATA/postgresql"
    # The same sorting as in development and the tests.
    runuser -u postgres -- initdb --pgdata="$DATA/postgresql" --encoding=UTF8 \
      --locale=en_US.UTF-8 --auth=reject >/dev/null
  fi
  # Apart from the step above, which could have been cut off in between.
  local include="include '/etc/filesacross/postgresql.conf'"
  grep -qxF "$include" "$DATA/postgresql/postgresql.conf" ||
    echo "$include" >>"$DATA/postgresql/postgresql.conf"
  systemctl enable --now postgresql.service
  local databases
  databases=$(runuser -u postgres -- psql -XAtc "SELECT datname FROM pg_database")
  grep -qx filesacross <<<"$databases" || runuser -u postgres -- createdb filesacross

  # These two wait for the first release.
  systemctl enable filesacross.service caddy.service filesacross-return.service
  systemctl enable --now filesacross-updates.timer
  say "ready for the first release"
}

monitoring() {
  # Memory on demand, compressed and never written to a disk, so that no secret reaches one.
  systemctl start dev-zram0.swap
  grep -q '^/dev/zram0 ' /proc/swaps || { say "the extra memory is not in use" >&2; return 1; }
  systemctl restart systemd-journald
  systemctl enable logrotate.timer
  systemctl restart logrotate.timer
  /opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a fetch-config -m ec2 -s \
    -c file:/etc/filesacross/cloudwatch-agent.json
}

case ${1:-} in
  configure | disk) "$1" ;;
  format-if-empty) format_if_empty "$2" ;;
  all) ./packages.sh; disk; configure; monitoring ;;
  *) echo "Usage: setup.sh disk|configure|all" >&2; exit 2 ;;
esac
