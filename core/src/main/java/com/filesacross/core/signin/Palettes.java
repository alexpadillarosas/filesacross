package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.practices.PracticeLock;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/**
 * Everybody chooses the colours for their own account, whatever the condition of the practice. The
 * History has no entry for it. The one of the practice is in its details.
 */
@ApplicationScoped
public class Palettes {

  private final Transactions transactions;
  private final Clock clock;

  public Palettes(Transactions transactions, Clock clock) {
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Nothing when another choice was stored since this version was seen, or when the choice is of
   * somebody else, as in {@link Modes#choose}.
   *
   * @param email of whoever chose
   * @param palette null for the same as the practice
   * @param seen the version that the page knew
   */
  public Optional<Palette.Stored> choose(
      PracticeScope scope, SignedIn who, String email, Palette palette, int seen) {
    return transactions.run(
        scope,
        connection -> {
          Accounts.hold(connection, who.person());
          PracticeLock.check(connection, clock, who, Action.CHOOSE_OWN_PALETTE);
          if (!Accounts.emailOf(connection, who.person()).equals(email)) {
            return Optional.empty();
          }
          var stored = stored(connection, who.person());
          if (stored.version() == seen) {
            store(connection, who.person(), palette);
            return Optional.of(stored(connection, who.person()));
          }
          return stored.own() == palette ? Optional.of(stored) : Optional.empty();
        });
  }

  private static Palette.Stored stored(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT p.palette, o.palette, p.palette_version
            FROM core.person p LEFT JOIN core.practice o ON o.id = p.practice_id
            WHERE p.id = ?\
            """)) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        answer.next();
        return Palette.Stored.read(answer, 1);
      }
    }
  }

  private static void store(Connection connection, UUID person, Palette palette)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET palette = ?, palette_version = palette_version + 1
            WHERE id = ?\
            """)) {
      change.setString(1, palette == null ? null : palette.name());
      change.setObject(2, person);
      change.executeUpdate();
    }
  }
}
