package com.filesacross.server.testing;

import jakarta.inject.Singleton;
import java.util.UUID;

/**
 * Files that arrived whole, written straight into the database, for the tests of their checks. They
 * don't go from step to step there, so the rule about that is off meanwhile.
 */
@Singleton
public class ArrivedFiles {

  public static final String TAG = "invented-1";

  private final SignInHelper helper;
  private final TestClock clock;

  public ArrivedFiles(SignInHelper helper, TestClock clock) {
    this.helper = helper;
    this.clock = clock;
  }

  /** What the store calls it is the same as its ID. */
  public UUID add(UUID practice, String state) {
    return add(practice, UUID.randomUUID(), state, "Invented record.zip");
  }

  public UUID add(UUID practice, UUID subject, String state, String name) {
    var id = UUID.randomUUID();
    var isArrived = !state.equals("UPLOADING");
    var isRemoving = state.equals("REMOVING");
    var isChecking = state.equals("CHECKING");
    var now = "'" + clock.instant() + "'";
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO core.incoming_file (id, practice_id, purpose, subject_id, stored_name, name, size,
          modified, part_size, started_at, delete_at, state, finished_at, etag, removing_since,
          next_try, checking_since, next_check, asked_at, compared)
        VALUES ('%s', '%s', 'RECORD', '%s', '%s', %s, 123, 1, 16777216, %s,
          %s::timestamptz + interval '3 days', '%s', %s, %s, %s, %s, %s, %s, %s, %s);
        SET session_replication_role = DEFAULT\
        """
            .formatted(
                id,
                practice,
                subject,
                id,
                isRemoving ? "NULL" : "'" + name + "'",
                now,
                now,
                state,
                isArrived ? now : "NULL",
                isArrived ? "'" + TAG + "'" : "NULL",
                isRemoving ? now : "NULL",
                isRemoving ? now : "NULL",
                isChecking ? now : "NULL",
                isChecking ? now : "NULL",
                state.equals("NEEDS_CONFIRMATION") ? now : "NULL",
                switch (state) {
                  case "CLEARED" -> "'MATCHED'";
                  case "NEEDS_CONFIRMATION" -> "'NOT_FOUND'";
                  default -> "NULL";
                }));
    return id;
  }

  public String stateOf(UUID file) {
    return of(file, "state");
  }

  /**
   * @param columns SQL
   */
  public String of(UUID file, String columns) {
    return helper
        .asAdministrator(
            "SELECT concat_ws(' ', %s) FROM core.incoming_file WHERE id = '%s'"
                .formatted(columns, file))
        .getFirst();
  }

  /** The reason and the inner name of a refused one, or nothing. */
  public String whyOf(UUID file) {
    return String.join(
        "",
        helper.asAdministrator(
            "SELECT concat_ws(' ', why, inner_name) FROM core.refused_file WHERE id = '%s'"
                .formatted(file)));
  }
}
