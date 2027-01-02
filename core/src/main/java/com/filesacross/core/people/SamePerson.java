package com.filesacross.core.people;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Whether two accounts of the practice of a transaction belong to the same person. */
public final class SamePerson {

  private SamePerson() {}

  /**
   * Also when somebody left and was invited again, which gives a new ID. The address stays with the
   * old one, so it says who that was. Whatever the roles are or were.
   */
  public static boolean is(Connection connection, UUID one, UUID other) throws SQLException {
    return !among(connection, List.of(one), other).isEmpty();
  }

  /** Those of these accounts that belong to the same person as the wanted one. */
  public static Set<UUID> among(Connection connection, Collection<UUID> accounts, UUID wanted)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT a.id FROM core.person a
            WHERE a.id = ANY (?)
              AND (a.id = ? OR a.email = (SELECT b.email FROM core.person b WHERE b.id = ?))\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", accounts.toArray()));
      question.setObject(2, wanted);
      question.setObject(3, wanted);
      try (var answer = question.executeQuery()) {
        var found = new HashSet<UUID>();
        while (answer.next()) {
          found.add(answer.getObject(1, UUID.class));
        }
        return found;
      }
    }
  }
}
