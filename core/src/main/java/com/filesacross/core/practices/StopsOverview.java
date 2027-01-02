package com.filesacross.core.practices;

import com.filesacross.core.details.AustralianState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What the Super Admin sees before stopping a practice or letting it go on.
 *
 * @param state where it is, or null until it said so
 * @param openWork how much is open in it
 * @param people who can sign in, or could after a reset
 * @param stops all there ever were, the newest first
 */
public record StopsOverview(
    UUID practice,
    String name,
    Abn abn,
    AustralianState state,
    int openWork,
    int people,
    List<Stop> stops) {

  /**
   * @param reason as the Super Admin typed it. No practice sees it
   * @param startedBy the name of the Super Admin, or null when nobody knows this one any more
   * @param endedAt null while it goes on
   * @param endedBy null while it goes on, or as above
   */
  public record Stop(
      UUID id,
      PracticeStopKind kind,
      String reason,
      Instant startedAt,
      String startedBy,
      Instant endedAt,
      String endedBy) {}

  /** The one of this kind that goes on. */
  public Optional<Stop> open(PracticeStopKind kind) {
    return stops.stream().filter(stop -> stop.kind() == kind && stop.endedAt() == null).findFirst();
  }
}
