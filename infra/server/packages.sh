#!/usr/bin/env bash
# Installs the programs of the server. Its own file, so that the test in infra/tests builds its copy
# of the server again only when this changes.
set -euo pipefail

# The same version as in infra/tests/compose.yaml. The checksums come from Caddy's release page.
CADDY_VERSION=2.11.9
CADDY_SHA512_ARM64=9e5e76d7888542924de2c25353ae87c5f77e2a22c5b1198633cae13688922282e05383d142599205c88d8d80eee5e967d291214d7abce4835329a191b20dd6e0
CADDY_SHA512_AMD64=0e85544340290a16ce4bfb76fe7d65e9de1bf3a6e67f5ccfff30b30d27ea4c73e078077b7bf3e58ae60b6b12e44327705287059c775bca5782e8ee85ea7edd75

echo "setup: installing the programs"
# Amazon Linux stays at the version of its image unless "latest" is asked for.
dnf --quiet --assumeyes --releasever=latest upgrade
dnf --quiet --assumeyes --releasever=latest install \
  java-25-amazon-corretto-headless postgresql18-server glibc-langpack-en \
  amazon-cloudwatch-agent logrotate zram-generator xfsprogs util-linux tar gzip findutils

case $(uname -m) in
  aarch64) kind=arm64 sum=$CADDY_SHA512_ARM64 ;;
  x86_64) kind=amd64 sum=$CADDY_SHA512_AMD64 ;;
  *) echo "Unknown processor" >&2; exit 1 ;;
esac
work=$(mktemp -d)
curl --fail --silent --show-error --location --retry 5 --output "$work/caddy.tar.gz" \
  "https://github.com/caddyserver/caddy/releases/download/v$CADDY_VERSION/caddy_${CADDY_VERSION}_linux_$kind.tar.gz"
echo "$sum  $work/caddy.tar.gz" | sha512sum --check --quiet
tar -xzf "$work/caddy.tar.gz" -C "$work" caddy
install -m 0755 "$work/caddy" /usr/local/bin/caddy
rm -rf "$work"
