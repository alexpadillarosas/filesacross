package com.filesacross.core.settings;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

/**
 * Cuts what gives access already to the time that counts now, for every setting that is {@link
 * Running#GIVES_ACCESS}. It never makes anything longer, and for most of it the database refuses
 * that, too. Safe to repeat.
 */
final class ShorterTimes {

  private static final String VALUES =
      "WITH v AS (SELECT make_interval(secs => ?) AS length, ?::timestamptz AS now)";

  /** Whose rows there are. */
  private enum Of {
    PLATFORM,
    PRACTICE,
    BOTH
  }

  /**
   * One statement, for the platform or the practice of the transaction. Whatever ended or was used
   * already stays as it is.
   */
  enum Cut {
    SESSIONS(
        Setting.SESSION_LENGTH,
        Of.BOTH,
        """
         UPDATE core.session SET expires_at = started_at + v.length FROM v
        WHERE expires_at > started_at + v.length\
        """),
    COMPUTERS(Setting.REMEMBERED_COMPUTER, Of.PRACTICE, Statements.COMPUTERS),
    /** With 0, no end is late enough for the table. */
    NO_COMPUTERS(Setting.REMEMBERED_COMPUTER, Of.PRACTICE, Statements.NO_COMPUTERS),
    COMPUTERS_OF_SUPER_ADMIN(
        Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN, Of.PLATFORM, Statements.COMPUTERS),
    NO_COMPUTERS_OF_SUPER_ADMIN(
        Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN, Of.PLATFORM, Statements.NO_COMPUTERS),
    /** Nothing says when the page asked for it. */
    QUESTIONS_FOR_PASSKEYS(
        Setting.PASSKEY_CHALLENGE,
        Of.PLATFORM,
        """
         UPDATE core.passkey_challenge SET expires_at = v.now + v.length FROM v
        WHERE expires_at > v.now + v.length\
        """),
    LINKS_OF_SUPER_ADMIN(Setting.SET_UP_LINK, Of.PLATFORM, Statements.LINKS_OF_PEOPLE),
    LINKS_AFTER_RESET(Setting.RESET_LINK, Of.PRACTICE, Statements.LINKS_OF_PEOPLE),
    INVITATIONS(
        Setting.INVITATION,
        Of.PRACTICE,
        """
         UPDATE core.invitation SET expires_at = sent_at + v.length FROM v
        WHERE state = 'OPEN' AND expires_at > sent_at + v.length\
        """),
    LINKS_IN_INVITATIONS(
        Setting.INVITATION,
        Of.PRACTICE,
        """
         UPDATE core.set_up_link SET expires_at = made_at + v.length FROM v
        WHERE invitation_id IS NOT NULL AND used_at IS NULL AND expires_at > made_at + v.length\
        """),
    CALLS_BEFORE_RESET(
        Setting.RESET_CALL,
        Of.PRACTICE,
        """
         UPDATE core.reset_call SET expires_at = called_at + v.length FROM v
        WHERE used_at IS NULL AND expires_at > called_at + v.length\
        """),
    /** From now, because nothing says when the person did the last thing. */
    HELP_FOR_PRACTICES(
        Setting.HELP_IDLE,
        Of.PLATFORM,
        """
         UPDATE core.practice_help SET ends_at = v.now + v.length FROM v
        WHERE ends_at > v.now + v.length\
        """),
    EMAILED_CODES(
        Setting.EMAILED_CODE,
        Of.PRACTICE,
        """
        , held AS (SELECT c.id FROM core.access_code c, v
          WHERE c.ended_at IS NULL AND c.expires_at > c.made_at + v.length ORDER BY c.id FOR UPDATE OF c)
         UPDATE core.access_code c SET expires_at = c.made_at + v.length FROM held, v
        WHERE c.id = held.id\
        """),
    CODES_ON_SCREEN(
        Setting.SIGNING_CODE,
        Of.PRACTICE,
        """
         UPDATE core.access_grant SET expires_at = made_at + v.length FROM v
        WHERE purpose IN ('SIGN_ON_TABLET', 'SIGN_ON_PHONE') AND opened_at IS NULL
          AND ended_at IS NULL AND expires_at > made_at + v.length\
        """),
    FORMS_ON_TABLET(
        Setting.TABLET_IDLE, Of.PRACTICE, Statements.IDLE.formatted("= 'SIGN_ON_TABLET'")),
    /** Also those that a link in an email opened. */
    FORMS_ON_PHONE(
        Setting.PHONE_IDLE,
        Of.PRACTICE,
        Statements.IDLE.formatted("IN ('SIGN_ON_PHONE', 'SIGN_BY_EMAIL')")),
    /** One that is over ends now, and not before somebody did the last thing in it. */
    FORMS_FOR_LONG(
        Setting.SIGNING_LONGEST,
        Of.PRACTICE,
        Statements.held("s.ends_at > greatest(s.started_at + v.length, v.now)")
            + " UPDATE core.visitor_session s SET"
            + " ends_at = least(s.ends_at, greatest(s.started_at + v.length, v.now))"
            + " FROM held, v WHERE s.grant_id = held.id"),
    /** From now, as a form. */
    LINKS_THAT_ARE_OPEN(
        Setting.LINK_IDLE,
        Of.PRACTICE,
        Statements.heldLinks("core.link_visit", "s.ends_at > v.now + v.length")
            + " UPDATE core.link_visit s SET ends_at = least(s.ends_at, v.now + v.length)"
            + " FROM held, v WHERE s.grant_id = held.id"),
    BROWSERS(
        Setting.REMEMBERED_BROWSER,
        Of.PRACTICE,
        Statements.heldLinks(
                "core.remembered_browser",
                "v.length > interval '0' AND s.ends_at > s.made_at + v.length")
            + " UPDATE core.remembered_browser s"
            + " SET ends_at = least(s.ends_at, s.made_at + v.length)"
            + " FROM held, v WHERE s.grant_id = held.id"),
    NO_BROWSERS(
        Setting.REMEMBERED_BROWSER,
        Of.PRACTICE,
        Statements.heldLinks("core.remembered_browser", "v.length = interval '0'")
            + " DELETE FROM core.remembered_browser s USING held WHERE s.grant_id = held.id"),
    /**
     * From now, as a form. One that its visitor is using at this moment gets its next end with the
     * new value anyway, so no practice waits for a stranger.
     */
    PUBLIC_PAGES(
        Setting.PHONE_IDLE,
        Of.PRACTICE,
        """
        , held AS (SELECT p.id FROM core.page_visit p, v
          WHERE p.ends_at > v.now + v.length FOR UPDATE OF p SKIP LOCKED)
         UPDATE core.page_visit p SET ends_at = v.now + v.length FROM held, v
        WHERE p.id = held.id\
        """),
    /** The same for those that began long ago. One that is over ends now. */
    PUBLIC_PAGES_FOR_LONG(
        Setting.SIGNING_LONGEST,
        Of.PRACTICE,
        """
        , held AS (SELECT p.id FROM core.page_visit p, v
          WHERE p.ends_at > greatest(p.started_at + v.length, v.now) FOR UPDATE OF p SKIP LOCKED)
         UPDATE core.page_visit p SET ends_at = greatest(p.started_at + v.length, v.now)
        FROM held, v WHERE p.id = held.id\
        """),
    /**
     * One that somebody uses at this moment ends with that, so no practice waits for a stranger.
     */
    CODES_OF_PUBLIC_PAGES(
        Setting.PAGE_CODE,
        Of.PRACTICE,
        """
        , held AS (SELECT c.id FROM core.page_code c, v
          WHERE c.ended_at IS NULL AND c.ends_at > c.made_at + v.length
          FOR UPDATE OF c SKIP LOCKED)
         UPDATE core.page_code c SET ends_at = c.made_at + v.length FROM held, v
        WHERE c.id = held.id\
        """);

    private final Setting setting;
    private final Of of;
    private final String sql;

    Cut(Setting setting, Of of, String sql) {
      this.setting = setting;
      this.of = of;
      this.sql = sql;
    }

    Setting setting() {
      return setting;
    }

    boolean isFor(boolean isPlatform) {
      return of == Of.BOTH || (of == Of.PLATFORM) == isPlatform;
    }

    /** In the scope of the transaction, with the value that counts there. */
    void run(Connection connection, Instant now) throws SQLException {
      try (var change = connection.prepareStatement(VALUES + sql)) {
        change.setDouble(1, SettingValues.time(connection, setting).toSeconds());
        change.setObject(2, now.atOffset(ZoneOffset.UTC));
        change.executeUpdate();
      }
    }
  }

  private static final class Statements {
    static final String COMPUTERS =
        """
         UPDATE core.remembered_computer SET ends_at = made_at + v.length FROM v
        WHERE v.length > interval '0' AND ends_at > made_at + v.length\
        """;
    static final String NO_COMPUTERS =
        " DELETE FROM core.remembered_computer USING v WHERE v.length = interval '0'";
    static final String LINKS_OF_PEOPLE =
        """
         UPDATE core.set_up_link SET expires_at = made_at + v.length FROM v
        WHERE person_id IS NOT NULL AND used_at IS NULL AND expires_at > made_at + v.length\
        """;

    /** From now, because nothing says when somebody did the last thing. */
    static final String IDLE =
        held("g.purpose %s AND s.ends_at > v.now + v.length")
            + " UPDATE core.visitor_session s SET ends_at = least(s.ends_at, v.now + v.length)"
            + " FROM held, v WHERE s.grant_id = held.id";

    /** Before the sessions, as everywhere. */
    static String held(String which) {
      return ", held AS (SELECT g.id FROM core.access_grant g"
          + " JOIN core.visitor_session s ON s.grant_id = g.id CROSS JOIN v"
          + " WHERE g.ended_at IS NULL AND "
          + which
          + " ORDER BY g.id FOR NO KEY UPDATE OF g)";
    }

    /** Before what is open with it, as everywhere. */
    static String heldLinks(String table, String which) {
      return ", held AS (SELECT g.id FROM core.access_grant g WHERE EXISTS (SELECT FROM "
          + table
          + " s CROSS JOIN v WHERE s.grant_id = g.id AND "
          + which
          + ") ORDER BY g.id FOR NO KEY UPDATE OF g)";
    }
  }

  private ShorterTimes() {}

  static List<Cut> of(Setting setting) {
    return Arrays.stream(Cut.values()).filter(cut -> cut.setting() == setting).toList();
  }
}
