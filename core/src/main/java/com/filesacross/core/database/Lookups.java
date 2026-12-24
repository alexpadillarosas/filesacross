package com.filesacross.core.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * Finds out to which practice something belongs, before that practice is known. Only these database
 * functions can (AD-3). They give IDs and nothing else.
 */
public final class Lookups {

  private Lookups() {}

  public static Optional<PracticeScope> session(Connection connection, byte[] tokenHash)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_session(?)", tokenHash);
  }

  public static Optional<PracticeScope> setUpLink(Connection connection, byte[] tokenHash)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_set_up_link(?)", tokenHash);
  }

  /**
   * @param id can be null, and then nothing is found
   */
  public static Optional<PracticeScope> rememberedComputer(Connection connection, UUID id)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_remembered_computer(?)", id);
  }

  public static Optional<PracticeScope> person(Connection connection, String email)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_person(?)", email);
  }

  private static Optional<PracticeScope> find(Connection connection, String sql, Object wanted)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      if (wanted instanceof byte[] hash) {
        question.setBytes(1, hash);
      } else if (wanted instanceof String text) {
        question.setString(1, text);
      } else {
        question.setObject(1, wanted, java.sql.Types.OTHER);
      }
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(PracticeScope.of(answer.getObject(1, UUID.class)))
            : Optional.empty();
      }
    }
  }
}
