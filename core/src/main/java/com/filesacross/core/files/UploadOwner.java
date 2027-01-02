package com.filesacross.core.files;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A module that files are sent for. Only it knows what a subject is (AD-1), and it hears of what
 * the server does with such files by itself.
 */
public interface UploadOwner {

  /**
   * Some files are over, and none of them was given up yet. Whatever must still be decided about
   * them is decided first, because their time can be another one since. In no transaction.
   */
  default void beforeGivingUp() {}

  /**
   * Whom the files of this subject must be about. Nothing when it isn't of this module.
   *
   * @param subject as below
   */
  default Optional<Wanted> wanted(Connection connection, UUID subject) throws SQLException {
    return Optional.empty();
  }

  /**
   * A file wasn't accepted, which is written down in this transaction. Only the file is held.
   *
   * @param subject as below
   */
  default void refused(Connection connection, UUID subject, RefusedWhy why) throws SQLException {}

  /**
   * Their time was over, so they were given up in this transaction. The practice is held.
   *
   * @param subject what they belonged to. One that isn't of this module is nothing to it
   */
  void gaveUp(Connection connection, UUID subject, int files) throws SQLException;

  /**
   * The time of these blocked files was over, so they were given up in this transaction. The
   * practice is held.
   *
   * @param subject as above
   */
  default void endedBlocked(Connection connection, UUID subject, List<UUID> files)
      throws SQLException {}
}
