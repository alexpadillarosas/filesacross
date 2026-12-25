package com.filesacross.core.practices;

import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.gate.Product;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.EnumSet;
import java.util.UUID;

/** Reads what the gate must know about the practice of a transaction. */
public final class PracticeStates {

  private PracticeStates() {}

  /** Null when the transaction works for no practice, as for the Super Admin. */
  public static PracticeState current(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT id, status = 'SUSPENDED',
                  ARRAY(SELECT o.product FROM core.practice_product o WHERE o.switched_on),
                  ARRAY(SELECT found_kind FROM core.current_checks(p.id)),
                  core.last_checked_identity(p.id) IS NOT NULL
                FROM core.practice p\
                """);
        var answer = question.executeQuery()) {
      if (!answer.next()) {
        return null;
      }
      var switchedOn = EnumSet.noneOf(Product.class);
      for (var product : (String[]) answer.getArray(3).getArray()) {
        switchedOn.add(Product.valueOf(product));
      }
      var checks = EnumSet.noneOf(PracticeCheck.class);
      for (var check : (String[]) answer.getArray(4).getArray()) {
        checks.add(PracticeCheck.valueOf(check));
      }
      return new PracticeState(
          answer.getObject(1, UUID.class),
          answer.getBoolean(2),
          checks,
          answer.getBoolean(5),
          switchedOn);
    }
  }
}
