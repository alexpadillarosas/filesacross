# Shared by check-release.sh and check-backup.sh: a throwaway server, and how it is asked. They set
# "work" (their folder), "NAME" (the beginning of the names of their containers) and "result".
# shellcheck shell=bash

IMAGE=filesacross-server-check

box() { docker exec "$BOX" "$@"; }
sum_of() { shasum -a 256 "$work/aws/releases/$1.tar.gz" | cut -d ' ' -f 1; }
# $1: version, then other arguments. The checksum is added, as GitHub does.
install_release() { box filesacross-release "$1" "$(sum_of "$1")" >"$answer" 2>&1; }
passed() { say "ok      $1"; }
# Shows what the server said, and goes on, so that every failure is seen.
problem() { say "PROBLEM $1" "$(cat "$answer" 2>/dev/null)"; result=1; }
check() {
  local name=$1
  shift
  if "$@" >"$answer" 2>&1; then passed "$name"; else problem "$name"; fi
}
check_not() {
  local name=$1
  shift
  if "$@" >"$answer" 2>&1; then problem "$name"; else passed "$name"; fi
}
# $1: what is tried, $2: what must be in the last answer
says() {
  if grep -q -- "$2" "$answer"; then passed "$1"; else problem "$1: it did not say \"$2\""; fi
}
current() { box readlink /opt/filesacross/current 2>/dev/null; }
version_of() {
  box curl -si --max-time 3 -H "Host: $1" "http://127.0.0.1:18080/api/$2/status" 2>/dev/null |
    tr -d '\r' | sed -n 's/^filesacross-version: //Ip'
}
# WAIT: how many seconds, when it is not 40
wait_until() {
  local limit=$((SECONDS + ${WAIT:-40}))
  until "$@"; do
    [ "$SECONDS" -lt "$limit" ] || return 1
    sleep 0.2
  done
}
# $1: how many characters, when that is not 40
random() { LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c "${1:-40}"; }

build_server_image() {
  docker build --quiet --tag "$IMAGE" --file infra/tests/server/Dockerfile infra >/dev/null ||
    fail "The throwaway server was not built."
}
systemd_runs() { box systemctl is-system-running 2>/dev/null | grep -qE 'running|degraded'; }
# $1: number. Each server has its own stored passwords. NETWORK: one without a way out, or nothing.
start_server() {
  BOX="$NAME-$1"
  mkdir "$work/$1" && parameters="$work/$1/parameters" && mkdir "$parameters" || exit 1
  answer="$work/$1/answer" first_answer="$work/$1/first"
  printf '%s\n' "$app_password" >"$parameters/db-password"
  printf '%s\n' "$migration_password" >"$parameters/migration-db-password"
  printf '%s\n' "$disposal_password" >"$parameters/disposal-db-password"
  printf '%s\n' "$link_key" >"$parameters/link-key-1"
  [ -z "${backup_passphrase:-}" ] || printf '%s\n' "$backup_passphrase" >"$parameters/backup-passphrase"
  chmod -R go+rX "$work/$1"
  # Systemd needs these rights. Its network has no way out, so no certificate is asked for.
  docker run --detach --name "$BOX" --privileged --cgroupns private --network "${NETWORK:-none}" \
    --tmpfs /run --tmpfs /tmp --volume /data --volume "$work/aws:/aws:ro" \
    --volume "$parameters:/aws/parameters:ro" "$IMAGE" >/dev/null ||
    fail "The throwaway server did not start."
  wait_until systemd_runs || fail "systemd did not start."
  box mkdir -p /etc/filesacross
  docker cp --quiet "$work/settings" "$BOX:/etc/filesacross/settings"
  check "setup.sh prepares the server" box /setup/setup.sh configure
}

# From then on, a release is also asked over HTTPS. curl on the server checks the certificate.
add_certificates() {
  box sh -c 'cp /aws/site.crt /etc/pki/ca-trust/source/anchors/ && update-ca-trust
    for host in app.filesacross.com secure.filesacross.com; do
      folder=/var/lib/caddy/caddy/certificates/acme-v02.api.letsencrypt.org-directory/$host
      mkdir -p $folder && cp /aws/site.crt $folder/$host.crt && cp /aws/site.key $folder/$host.key &&
        echo "{\"sans\":[\"$host\"],\"issuer_data\":null}" >$folder/$host.json
    done
    chown -R caddy: /var/lib/caddy/caddy && systemctl restart caddy'
}

# The end of each part.
show_logs() {
  if [ "$result" -ne 0 ]; then
    say "" "Logs of the server:"
    box sh -c 'tail -n 40 /var/log/filesacross/release.log; tail -n 15 /var/log/filesacross/server.log \
      /var/log/filesacross/web.log; journalctl --no-pager -n 40' 2>&1 | cut -c1-400
  fi
  exit "$result"
}
