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
  # As whole words, because six digits can be a part of a longer number, such as a time. Each place
  # in the log where a word can begin is looked up in the list. One pattern of all secrets took 23
  # minutes for the hundreds of thousands of the Java tests.
  lines=$(perl -e '
    open(my $list, "<", shift) or die;
    my (%known, %lengths, %short);
    while (<$list>) {
      chomp;
      next if !length || $known{$_}++;
      if (length >= 4) { $lengths{substr($_, 0, 4)}{length $_} = 1 } else { $short{length $_} = 1 }
    }
    open(my $log, "<", shift) or die;
    LINE: while (<$log>) {
      while (/(?<!\w)(?=(.{1,4}))/gs) {
        my ($at, $start) = ($-[0], $1);
        for my $length (keys %{ $lengths{$start} // {} }, keys %short) {
          next if $at + $length > length || !$known{substr($_, $at, $length)};
          next if substr($_, $at + $length, 1) =~ /\w/;
          print "$.\n";
          next LINE;
        }
      }
    }
  ' "$secrets" "$log") || { echo "$log could not be checked" >&2; exit 1; }
  lines=$(printf '%s\n' "$lines" | head -n 20 | xargs)
  if [ -n "$lines" ]; then
    echo "$log holds a known secret in line $lines" >&2
    result=1
  fi
done
[ "$result" -ne 0 ] || echo "None of the $(sort -u "$secrets" | grep -c .) known secrets is in the logs"
exit "$result"
