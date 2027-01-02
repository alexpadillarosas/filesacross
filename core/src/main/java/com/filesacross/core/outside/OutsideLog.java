package com.filesacross.core.outside;

import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Notes the changes that a restored backup must not undo. The entry is added in the transaction of
 * the change, so there is never one without the other, and {@link OutsideWork} writes it outside
 * the database afterwards. Writing it first would be wrong: after a restore, a change that never
 * happened would count.
 */
@ApplicationScoped
public class OutsideLog {

  private final Clock clock;

  public OutsideLog(Clock clock) {
    this.clock = clock;
  }

  /**
   * The database gives it its number at the very end of the transaction, so whatever follows can
   * wait for somebody else without keeping every other practice waiting.
   *
   * @param mark stands for one state of the subject, when the entry isn't about a later one. It is
   *     random, and null for the kinds that have none
   */
  public void add(Connection connection, OutsideEntry.Kind kind, UUID subject, UUID mark)
      throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.outside_entry (id, kind, subject_id, mark, happened_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setString(2, kind.name());
      change.setObject(3, subject);
      change.setObject(4, mark, Types.OTHER);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** As above, for the kinds without a mark. */
  public void add(Connection connection, OutsideEntry.Kind kind, UUID subject) throws SQLException {
    add(connection, kind, subject, null);
  }
}
