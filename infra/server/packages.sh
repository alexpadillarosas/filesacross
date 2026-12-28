#!/usr/bin/env bash
# Installs the programs of the server. Its own file, so that the test in infra/tests builds its copy
# of the server again only when this changes. It does one part at a time there, or all of them:
#   packages.sh [system|caddy|pgbackrest]
set -euo pipefail

# The same version as in infra/tests/compose.yaml. The checksums come from Caddy's release page.
CADDY_VERSION=2.11.9
CADDY_SHA512_ARM64=9e5e76d7888542924de2c25353ae87c5f77e2a22c5b1198633cae13688922282e05383d142599205c88d8d80eee5e967d291214d7abce4835329a191b20dd6e0
CADDY_SHA512_AMD64=0e85544340290a16ce4bfb76fe7d65e9de1bf3a6e67f5ccfff30b30d27ea4c73e078077b7bf3e58ae60b6b12e44327705287059c775bca5782e8ee85ea7edd75
# From pgBackRest's release page. Amazon Linux doesn't have it, so it is built here from its source.
PGBACKREST_VERSION=2.60.2
PGBACKREST_SHA256=eef41e7fdafb9259fcbc5ffe7353933b25fbf8ddcafff5ad6ad8d5d1281b3857

# A slow or broken connection is tried again.
download() {
  curl --fail --silent --show-error --location --retry 5 --retry-all-errors --output "$1" "$2"
}

system() {
  echo "setup: installing the programs"
  # Amazon Linux stays at the version of its image unless "latest" is asked for.
  dnf --quiet --assumeyes --releasever=latest upgrade
  # Java makes the PDF of a signed form with its own fonts, but can't read any without fontconfig. Its
  # package only recommends that.
  dnf --quiet --assumeyes --releasever=latest install \
    java-25-amazon-corretto-headless fontconfig postgresql18-server postgresql18-contrib glibc-langpack-en \
    amazon-cloudwatch-agent logrotate zram-generator xfsprogs util-linux tar gzip findutils
}

caddy() {
  local kind sum
  case $(uname -m) in
    aarch64) kind=arm64 sum=$CADDY_SHA512_ARM64 ;;
    x86_64) kind=amd64 sum=$CADDY_SHA512_AMD64 ;;
    *) echo "Unknown processor" >&2; exit 1 ;;
  esac
  download "$work/caddy.tar.gz" \
    "https://github.com/caddyserver/caddy/releases/download/v$CADDY_VERSION/caddy_${CADDY_VERSION}_linux_$kind.tar.gz"
  echo "$sum  $work/caddy.tar.gz" | sha512sum --check --quiet
  tar -xzf "$work/caddy.tar.gz" -C "$work" caddy
  install -m 0755 "$work/caddy" /usr/local/bin/caddy
}

pgbackrest() {
  echo "setup: building pgBackRest"
  # Only for the building. Removed again below.
  local builders=(meson gcc postgresql18-private-devel openssl-devel libxml2-devel lz4-devel libzstd-devel
    zlib-devel bzip2-devel)
  dnf --quiet --assumeyes --releasever=latest install "${builders[@]}" \
    libxml2 lz4-libs libzstd zlib bzip2-libs openssl-libs postgresql18-private-libs
  download "$work/pgbackrest.tar.gz" \
    "https://github.com/pgbackrest/pgbackrest/releases/download/release/$PGBACKREST_VERSION/pgbackrest-$PGBACKREST_VERSION.tar.gz"
  echo "$PGBACKREST_SHA256  $work/pgbackrest.tar.gz" | sha256sum --check --quiet
  mkdir "$work/pgbackrest"
  tar -xzf "$work/pgbackrest.tar.gz" --strip-components=1 -C "$work/pgbackrest"
  meson setup "$work/built" "$work/pgbackrest" --buildtype=release -Dlibssh2=disabled -Dlibsystemd=disabled \
    -Dlibzstd=enabled >/dev/null
  ninja -C "$work/built" -j 2 src/pgbackrest >"$work/log" || { tail -n 40 "$work/log" >&2; return 1; }
  install -m 0755 "$work/built/src/pgbackrest" /usr/local/bin/pgbackrest
  dnf --quiet --assumeyes remove "${builders[@]}" >/dev/null
  # Still complete without them.
  /usr/local/bin/pgbackrest version
}

work=$(mktemp -d)
case ${1:-all} in
  system | caddy | pgbackrest) "$1" ;;
  all) system; caddy; pgbackrest ;;
  *) echo "Usage: packages.sh [system|caddy|pgbackrest]" >&2; exit 2 ;;
esac
rm -rf "$work"
