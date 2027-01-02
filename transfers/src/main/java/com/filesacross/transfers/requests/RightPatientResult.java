package com.filesacross.transfers.requests;

import java.util.List;
import java.util.UUID;

/**
 * What came of confirming that all files belong to the right Patient. Except with {@link Done},
 * nothing changed.
 */
public sealed interface RightPatientResult {

  /**
   * It is confirmed, and every copy is being deleted. Also when it was before, with the same newest
   * time that files came. Which files a page showed of it isn't compared any more then.
   */
  record Done() implements RightPatientResult {}

  /** Not in this practice. */
  record NotFound() implements RightPatientResult {}

  /**
   * Nobody ever downloaded these, so nobody can have checked them.
   *
   * @param files their IDs, at least one
   */
  record NotDownloaded(List<UUID> files) implements RightPatientResult {}

  /**
   * The practice has other files now than those that the page showed, or another one is blocked.
   */
  record FilesChanged() implements RightPatientResult {}

  /** Missing files are being checked, and would be deleted. Somebody who knows that can go on. */
  record AdditionsRunning() implements RightPatientResult {}

  /** It isn't at Received any more, so there is nothing to confirm. */
  record RequestChanged() implements RightPatientResult {}
}
