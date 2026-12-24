package com.filesacross.core.identity;

import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.identity.Identity.Part;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What the checks of a practice say about it at this moment.
 *
 * @param version goes up with each change of the details in {@link Identity}
 * @param now the details as they are, which can be incomplete
 * @param checks those that count for these details
 * @param lastChecked the newest details with all three checks, or null when there never were any
 */
public record Standing(int version, Identity now, Set<PracticeCheck> checks, Checked lastChecked) {

  /** Details as they were checked, which nothing changes any more. */
  public record Checked(UUID id, Identity identity, Instant at) {}

  public Standing {
    checks = Set.copyOf(checks);
  }

  public boolean isChecked() {
    return checks.size() == PracticeCheck.values().length;
  }

  /** It was checked, and its details have changed since, so it can't send any more. */
  public boolean isStopped() {
    return lastChecked != null && !isChecked();
  }

  /** What is different now. Also empty when everything was changed back, which doesn't count. */
  public List<Part> changed() {
    return isStopped() ? now.differencesTo(lastChecked.identity()) : List.of();
  }
}
