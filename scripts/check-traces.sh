#!/usr/bin/env bash
# Looks for signed addresses of uploads in the traces that a failed browser test left (Story 4.2). Such
# a trace also holds what is in the files, and GitHub keeps it for some days. So one that has them is
# deleted, and the run fails. A test that uploads something switches its trace off.
#   scripts/check-traces.sh <folder>
set -u

[ -d "$1" ] || exit 0
result=0
while IFS= read -r -d '' trace; do
  # Counted, because "grep -q" would end while the rest is still coming.
  found=$(unzip -p "$trace" | grep -ac 'X-Amz-Signature')
  case $found in
    0) ;;
    [1-9]*)
      echo "$trace held a signed address of an upload, and was deleted" >&2
      rm -f "$trace"
      result=1
      ;;
    *) echo "$trace could not be checked" >&2; result=1 ;;
  esac
done < <(find "$1" -name '*.zip' -type f -print0)
exit "$result"
