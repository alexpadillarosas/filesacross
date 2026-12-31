package com.filesacross.core.files;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * A module that files are sent for. Only it knows what a subject is (AD-1), and it hears of what
 * the server does with such files by itself.
 */
public interface UploadOwner {

  /**
   * Their time was over, so they were given up in this transaction. The practice is held.
   *
   * @param subject what they belonged to. One that isn't of this module is nothing to it
   */
  void gaveUp(Connection connection, UUID subject, int files) throws SQLException;
}
