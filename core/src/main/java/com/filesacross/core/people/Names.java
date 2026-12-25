package com.filesacross.core.people;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** What the people of the practice of a transaction are called. */
public final class Names {

  private Names() {}

  /** Also of those who left. Somebody without a name, or of another practice, isn't there. */
  public static Map<UUID, String> of(Connection connection, Collection<UUID> people)
      throws SQLException {
    var names = new HashMap<UUID, String>();
    try (var question =
        connection.prepareStatement(
            "SELECT id, name FROM core.person WHERE id = ANY (?) AND name IS NOT NULL")) {
      question.setArray(1, connection.createArrayOf("uuid", people.toArray()));
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          names.put(answer.getObject(1, UUID.class), answer.getString(2));
        }
      }
    }
    return names;
  }
}
