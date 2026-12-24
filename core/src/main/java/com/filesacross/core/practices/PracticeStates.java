package com.filesacross.core.practices;

import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.gate.Product;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.EnumSet;
import java.util.UUID;

/** Reads what the gate must know about the practice of a transaction. */
public final class PracticeStates {

  /** Nothing can confirm yet that a practice is genuine. The story that adds it reads it here. */
  private static final boolean CHECKED = false;

  private PracticeStates() {}

  /** Null when the transaction works for no practice, as for the Super Admin. */
  public static PracticeState current(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT id, status = 'SUSPENDED',
                  ARRAY(SELECT o.product FROM core.practice_product o WHERE o.switched_on)
                FROM core.practice\
                """);
        var answer = question.executeQuery()) {
      if (!answer.next()) {
        return null;
      }
      var switchedOn = EnumSet.noneOf(Product.class);
      for (var product : (String[]) answer.getArray(3).getArray()) {
        switchedOn.add(Product.valueOf(product));
      }
      return new PracticeState(
          answer.getObject(1, UUID.class), answer.getBoolean(2), CHECKED, switchedOn);
    }
  }
}
