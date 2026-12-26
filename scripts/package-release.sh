#!/usr/bin/env bash
# Puts one release together, as infra/server/bin/filesacross-release expects it.
#   scripts/package-release.sh <version> <built server> <folder for the package>
# Needs the finished pages in staff-app/dist and secure-app/dist.
set -euo pipefail
cd "$(dirname "$0")/.."

version=$1 server=$2 output=$3
[[ $version =~ ^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}-[0-9a-f]{40}$ ]] || {
  echo "Not a version: use the number and the full commit, such as 1.0.0-<commit>" >&2
  exit 1
}
for part in "$server/quarkus-run.jar" staff-app/dist/index.html secure-app/dist/index.html; do
  [ -f "$part" ] || { echo "$part is missing. Build it first." >&2; exit 1; }
done

work=$(mktemp -d "${TMPDIR:-/tmp}/filesacross-package.XXXXXX")
trap 'rm -rf "$work"' EXIT
echo "$version" >"$work/VERSION"
cp -R "$server" "$work/server"
cp -R staff-app/dist "$work/staff-app"
cp -R secure-app/dist "$work/secure-app"
cp infra/caddy/Caddyfile "$work/Caddyfile"
cp infra/database/create-roles.sh "$work/create-roles.sh"
# Readable by the services, whatever the rights here are.
chmod -R u=rwX,go=rX "$work"
mkdir -p "$output"
# The same content always gives the same package, so that it can be compared: one time for all files,
# and a fixed order.
find "$work" -exec touch -h -t 202001010000 {} +
(cd "$work" && find . | LC_ALL=C sort |
  COPYFILE_DISABLE=1 TZ=UTC tar --no-xattrs --no-recursion -cf - -T -) | gzip -n >"$output/$version.tar.gz"
