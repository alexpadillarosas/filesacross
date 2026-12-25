package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Who opened a Request, the last one first.
 *
 * @param hasMore whether there are older ones
 */
public record Openings(List<Opening> openings, boolean hasMore) {

  /**
   * @param name as it is now, also of somebody who left, or null for none
   */
  public record Opening(UUID id, String name, Instant at) {}
}
