package com.filesacross.server.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reads the structure of the database, and says what is missing for the separation between
 * practices (AD-3, Q-3, Q-4). It finds every table by itself.
 */
final class PracticeTables {

  /**
   * Tables that belong to no practice. Each needs a reason:
   *
   * <ul>
   *   <li>setting: numbers of the platform. Only its own transactions write them
   *   <li>setting_for_open_work: which of them count for open work, too. As above
   *   <li>email_wording: the words of emails, for every practice. As above
   *   <li>sign_in_try: counts by hashes of what was typed, also for people who don't exist
   *   <li>network_try: counts by a keyed hash of an address over all practices, and says nothing
   *       about any of them
   *   <li>directory_entry: the list of Old Practices that every practice sees (AD-14). Who added
   *       one is in directory_addition, which belongs to a practice
   *   <li>directory_address: their confirmed addresses, as above. Who confirmed one is in
   *       directory_call, which belongs to a practice
   * </ul>
   */
  static final Set<String> SHARED =
      Set.of(
          "core.setting",
          "core.setting_for_open_work",
          "core.email_wording",
          "core.sign_in_try",
          "core.network_try",
          "transfers.directory_entry",
          "transfers.directory_address");

  /**
   * Tables with a practice_id where no practice may ever have a row. Each needs a CHECK that says
   * so:
   *
   * <ul>
   *   <li>passkey, passkey_challenge: only the Super Admin has passkeys
   * </ul>
   */
  static final Set<String> ONLY_PLATFORM = Set.of("core.passkey", "core.passkey_challenge");

  /** The practices themselves: their ID is the practice. */
  static final String PRACTICE = "core.practice";

  /**
   * Every schema except those of PostgreSQL itself, temporary ones, and Flyway's list. Names that
   * begin with "pg_" are reserved, so nobody can make one.
   */
  static final String OUR_SCHEMAS =
      "(nspname !~ '^pg_' AND nspname NOT IN ('information_schema', 'migrations'))";

  /**
   * IDs that no foreign key checks. Each needs a reason:
   *
   * <ul>
   *   <li>history: an entry stays when what it is about is deleted
   *   <li>practice_check.checked_by, reset_call.called_by, directory_call.decided_by_platform,
   *       email_wording.made_by: the Super Admin belongs to no practice
   *   <li>access_grant.subject_id: what a visitor may see belongs to another module, which looks
   *       for it only in the practice of the grant
   *   <li>stored_file.subject_id: what a file belongs to is in another module, as above
   *   <li>stored_file.stored_name: made by chance, and only the store of files has it too
   *   <li>email.about_id: what the email is about is in another module, as above
   *   <li>recovery_code.set_id: a set has no row of its own
   *   <li>directory_address.mark, link_visit.basis, remembered_browser.basis: made by chance for
   *       one confirmation of an address, whose row can go before what was opened with it
   *   <li>request_opening.page_id: made by the browser for one page
   *   <li>practice.form_id, invitation.form_id, directory_addition.form_id, directory_call.form_id,
   *       signing_pack.form_id: made by the browser for one form
   * </ul>
   */
  static final Set<String> WITHOUT_LINK =
      Set.of(
          "core.history.actor_id",
          "core.history.subject_id",
          "core.history.practice_id",
          "core.access_grant.subject_id",
          "core.email.about_id",
          "core.email_wording.made_by",
          "core.stored_file.subject_id",
          "core.stored_file.stored_name",
          "core.recovery_code.set_id",
          "core.practice.form_id",
          "core.practice_check.checked_by",
          "core.link_visit.basis",
          "core.remembered_browser.basis",
          "core.reset_call.called_by",
          "core.invitation.form_id",
          "transfers.directory_addition.form_id",
          "transfers.directory_address.mark",
          "transfers.directory_call.decided_by_platform",
          "transfers.directory_call.form_id",
          "transfers.signing_pack.form_id",
          "transfers.request_opening.page_id");

  private static final String NOBODY = "'00000000-0000-0000-0000-000000000000'::uuid";

  private static final String OF_THIS_PRACTICE = "(practice_id = core.current_practice())";
  private static final String OF_THIS_PRACTICE_OR_PLATFORM =
      "((practice_id = core.current_practice())"
          + " OR ((practice_id IS NULL) AND core.is_platform()))";
  private static final String THE_PRACTICE = "(id = core.current_practice())";

  private PracticeTables() {}

  /** Those with a practice_id. */
  static List<String> owned(Connection connection) throws SQLException {
    return rows(
        connection,
        """
        SELECT format('%I.%I', nspname, relname) FROM pg_class c
          JOIN pg_namespace n ON n.oid = relnamespace
          JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'practice_id'
        WHERE c.relkind IN ('r', 'p') AND NOT a.attisdropped AND \
        """
            + OUR_SCHEMAS
            + " ORDER BY 1");
  }

  static List<String> problems(Connection connection) throws SQLException {
    var owned = owned(connection);
    var problems = new ArrayList<String>();
    for (var other :
        rows(
            connection,
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace WHERE relkind NOT IN ('r', 'i', 'S', 't', 'c') AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      problems.add(other + " is no plain table, so this test can't say who sees its rows");
    }
    for (var table :
        rows(
            connection,
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace WHERE relkind = 'r' AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      if (SHARED.contains(table)) {
        if (owned.contains(table)) {
          problems.add(table + " has a practice_id, so take it out of PracticeTables.SHARED");
        }
      } else if (owned.contains(table) || table.equals(PRACTICE)) {
        checkPolicies(connection, table, problems);
      } else {
        problems.add(
            table + " needs a practice_id, or a reason in PracticeTables.SHARED why it has none");
      }
    }
    checkLinks(connection, owned, problems);
    checkIds(connection, problems);
    checkNobody(connection, problems);
    return problems;
  }

  private static void checkPolicies(Connection connection, String table, List<String> problems)
      throws SQLException {
    if (!isTrue(
        connection,
        "SELECT relrowsecurity AND relforcerowsecurity FROM pg_class WHERE oid = '%s'::regclass"
            .formatted(table))) {
      problems.add(table + " needs ENABLE and FORCE ROW LEVEL SECURITY");
    }
    var expected =
        table.equals(PRACTICE)
            ? THE_PRACTICE
            : isTrue(
                    connection,
                    """
                    SELECT attnotnull FROM pg_attribute
                    WHERE attrelid = '%s'::regclass AND attname = 'practice_id'\
                    """
                        .formatted(table))
                ? OF_THIS_PRACTICE
                : OF_THIS_PRACTICE_OR_PLATFORM;
    // The role of the lookup functions reads, and only the columns that it was given. A RESTRICTIVE
    // policy only takes something away, here from the role that deletes.
    var others =
        rows(
            connection,
            """
            SELECT concat_ws(' ', cmd, permissive, roles, qual, 'CHECK', with_check) FROM pg_policies
            WHERE format('%%I.%%I', schemaname, tablename) = '%s'
              AND (roles, cmd, qual) IS DISTINCT FROM ('{filesacross_lookup}', 'SELECT', 'true')
              AND (roles, permissive) IS DISTINCT FROM ('{filesacross_disposal}', 'RESTRICTIVE')\
            """
                .formatted(table));
    var wanted = "ALL PERMISSIVE {public} " + expected + " CHECK";
    if (!others.equals(List.of(wanted))) {
      problems.add(table + " needs exactly the policy " + wanted + ", and has " + others);
    }
  }

  /**
   * A link that leaves out the practice, or can be null there, could point at another one's row.
   */
  private static void checkLinks(Connection connection, List<String> owned, List<String> problems)
      throws SQLException {
    for (var link :
        rows(
            connection,
            """
            SELECT concat_ws('|', k.conname, format('%I.%I', n.nspname, c.relname),
              (SELECT format('%I.%I', nspname, relname) FROM pg_class t
                 JOIN pg_namespace ON pg_namespace.oid = t.relnamespace WHERE t.oid = k.confrelid),
              EXISTS (
                SELECT FROM unnest(k.conkey, k.confkey) AS pair (here, there)
                  JOIN pg_attribute h ON h.attrelid = k.conrelid AND h.attnum = here
                  JOIN pg_attribute t ON t.attrelid = k.confrelid AND t.attnum = there
                WHERE (h.attname, t.attname) = ('practice_id', 'practice_id') AND h.attnotnull
                  OR (h.attname, t.attname) = ('practice_key', 'practice_key') AND h.attnotnull
                    AND h.attgenerated = 's' AND t.attgenerated = 's'
                    AND (SELECT count(DISTINCT pg_get_expr(adbin, adrelid)) = 1
                           AND min(pg_get_expr(adbin, adrelid)) LIKE 'COALESCE(practice_id, %'
                         FROM pg_attrdef WHERE (adrelid, adnum) IN
                           ((k.conrelid, here), (k.confrelid, there)))),
              (SELECT string_agg(attname, ',') FROM pg_attribute
                WHERE attrelid = k.conrelid AND attnum = ANY (k.conkey)))
            FROM pg_constraint k JOIN pg_class c ON c.oid = k.conrelid
              JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE k.contype = 'f' AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      var parts = link.split("\\|");
      var from = parts[1];
      var to = parts[2];
      if (!owned.contains(to) && !to.equals(PRACTICE)) {
        continue;
      }
      if (!owned.contains(from)) {
        problems.add(from + " links to " + to + ", so it needs a practice_id too");
      } else if (to.equals(PRACTICE)) {
        if (!parts[4].equals("practice_id")) {
          problems.add(
              from + " links to " + to + " from " + parts[4] + ". Only practice_id may do that");
        }
      } else if (!parts[3].equals("t")) {
        problems.add(
            from
                + " links to "
                + to
                + " without the practice. The foreign key "
                + parts[0]
                + " needs practice_id, or practice_key when practice_id can be null");
      }
    }
  }

  /**
   * An ID without a foreign key could be one of another practice. A practice_id is also checked
   * when the practice_key made from it is.
   */
  private static void checkIds(Connection connection, List<String> problems) throws SQLException {
    for (var column :
        rows(
            connection,
            """
            SELECT format('%I.%I.%I', nspname, relname, attname) FROM pg_attribute a
              JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE relkind IN ('r', 'p') AND attnum > 0 AND NOT attisdropped
              AND atttypid IN ('uuid'::regtype, 'uuid[]'::regtype)
              AND attname NOT IN ('id', 'practice_key')
              AND NOT EXISTS (
                SELECT FROM pg_constraint k JOIN pg_attribute l
                  ON l.attrelid = k.conrelid AND l.attnum = ANY (k.conkey)
                WHERE k.contype = 'f' AND k.conrelid = c.oid
                  AND (l.attnum = a.attnum
                    OR (a.attname, l.attname) = ('practice_id', 'practice_key')))
              AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      if (!WITHOUT_LINK.contains(column)) {
        problems.add(
            column
                + " needs a foreign key, or a reason in PracticeTables.WITHOUT_LINK why it has"
                + " none");
      }
    }
  }

  /** The practice_key of "no practice" is all zeros, so no practice may have that ID. */
  private static void checkNobody(Connection connection, List<String> problems)
      throws SQLException {
    for (var table :
        rows(
            connection,
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace
              JOIN pg_attribute a ON a.attrelid = c.oid AND NOT attisdropped
                AND (attname = 'practice_key'
                  OR attname = 'id' AND (nspname, relname) = ('core', 'practice'))
            WHERE relkind = 'r' AND NOT EXISTS (
              SELECT FROM pg_constraint WHERE conrelid = c.oid AND contype = 'c' AND convalidated
                AND pg_get_constraintdef(oid) = format('CHECK ((%s <> %s))',
                  CASE attname WHEN 'id' THEN 'id' ELSE 'practice_id' END, $$NOBODY$$)) AND \
            """
                    .replace("NOBODY", NOBODY)
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      problems.add(table + " needs a CHECK that its practice isn't " + NOBODY);
    }
  }

  private static boolean isTrue(Connection connection, String sql) throws SQLException {
    return rows(connection, sql).equals(List.of("t"));
  }

  static List<String> rows(Connection connection, String sql) throws SQLException {
    var rows = new ArrayList<String>();
    try (var statement = connection.createStatement();
        var answer = statement.executeQuery(sql)) {
      while (answer.next()) {
        rows.add(answer.getString(1));
      }
    }
    return rows;
  }
}
