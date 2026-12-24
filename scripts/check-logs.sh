#!/usr/bin/env bash
# Looks for known invented secrets in the logs of a test run: email addresses, passwords, codes, keys
# and tokens (Q-15). It never repeats what it finds, only where.
#   scripts/check-logs.sh <file with one secret on each line> <log>...
set -u

secrets=$1
shift
# An empty list or log would prove nothing.
for file in "$secrets" "$@"; do
  [ -s "$file" ] || { echo "$file is missing or empty, so the logs can't be checked." >&2; exit 1; }
done
result=0
for log in "$@"; do
  # As whole words, because six digits can be a part of a longer number, such as a time.
  # Not with grep, which takes a minute for the many thousand secrets of the Java tests.
  lines=$(perl -e '
    open(my $list, "<", shift) or die; chomp(my @secrets = <$list>);
    my $any = join("|", map { quotemeta } grep { length } @secrets);
    open(my $log, "<", shift) or die;
    while (<$log>) { print "$.\n" if /(?<!\w)(?:$any)(?!\w)/ }
  ' "$secrets" "$log") || { echo "$log could not be checked" >&2; exit 1; }
  lines=$(printf '%s\n' "$lines" | head -n 20 | xargs)
  if [ -n "$lines" ]; then
    echo "$log holds a known secret in line $lines" >&2
    result=1
  fi
done
[ "$result" -ne 0 ] || echo "None of the $(sort -u "$secrets" | grep -c .) known secrets is in the logs"
exit "$result"
