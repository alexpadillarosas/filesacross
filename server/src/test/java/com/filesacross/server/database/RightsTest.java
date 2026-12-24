package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the running server may do with each table, and what it can never do. */
@ServerTest
class RightsTest {

  @Inject Transactions transactions;
  @Inject History history;
  @Inject SignInHelper helper;

  @BeforeEach
  void oneEntry() {
    helper.startEmpty();
    transactions.run(connection -> {
      history.record(connection, HistoryEvent.SIGN_IN_REFUSED, Actor.VISITOR, null);
      return null;
    });
  }

  /** HISTORY_CHANGE (Q-17). */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.history SET type = 'SIGNED_IN'",
        "UPDATE core.history SET details = '{}' WHERE false",
        "DELETE FROM core.history",
        "TRUNCATE core.history",
        "DROP TABLE core.history",
        "ALTER TABLE core.history DISABLE TRIGGER ALL",
        "INSERT INTO core.history SELECT * FROM core.history ON CONFLICT (id) DO UPDATE SET type = 'X'"
      })
  void theApplicationCannotChangeTheHistory(String statement) {
    assertRefused(statement);
    assertThat(helper.history()).containsExactly("SIGN_IN_REFUSED VISITOR");
  }

  /** No page can create an account, because the server itself can't. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'SUPER_ADMIN', now())",
        "UPDATE core.person SET email = 'a@b.example'",
        "UPDATE core.person SET role = 'SUPER_ADMIN'",
        "DELETE FROM core.person",
        "INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), '', now(), now())",
        "UPDATE core.set_up_link SET expires_at = now()",
        "UPDATE core.set_up_link SET token_hash = ''",
        "UPDATE core.session SET expires_at = now()",
        "UPDATE core.session SET step = NULL",
        "UPDATE core.recovery_code SET code_hash = ''",
        "UPDATE core.recovery_code SET person_id = gen_random_uuid()",
        "UPDATE core.remembered_computer SET ends_at = now()",
        "UPDATE core.remembered_computer SET person_id = gen_random_uuid()",
        "INSERT INTO core.setting VALUES ('sign-in.lock', 5)"
      })
  void theApplicationCannotCreateAnAccountOrALink(String statement) {
    assertRefused(statement);
  }

  @Test
  void theApplicationHasExactlyTheseRights() {
    assertThat(
            helper.asOwner(
                """
                SELECT table_name || ' ' || string_agg(privilege_type, ' ' ORDER BY privilege_type)
                FROM information_schema.role_table_grants
                WHERE grantee IN ('filesacross_app', 'PUBLIC') AND table_schema IN ('core', 'transfers')
                GROUP BY table_name ORDER BY table_name\
                """))
        .containsExactly(
            "history INSERT SELECT",
            "person SELECT",
            "recovery_code DELETE INSERT SELECT",
            "remembered_computer DELETE INSERT SELECT",
            "session DELETE INSERT SELECT",
            "set_up_link SELECT",
            "setting SELECT",
            "sign_in_try DELETE INSERT SELECT UPDATE");
    assertThat(
            helper.asOwner(
                """
                SELECT table_name || ' ' || string_agg(column_name, ' ' ORDER BY column_name)
                FROM information_schema.column_privileges
                WHERE grantee = 'filesacross_app' AND privilege_type = 'UPDATE'
                  AND table_name <> 'sign_in_try'
                GROUP BY table_name ORDER BY table_name\
                """))
        .containsExactly(
            "person authenticator_last_step authenticator_secret password_hash set_up_at",
            "recovery_code saved_at used_at",
            "remembered_computer token_hash",
            "session new_authenticator_secret",
            "set_up_link authenticator_secret used_at");
  }

  /** Q-7: also with the strongest role, the tables refuse what makes no sense. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'Capital@b.example', 'SUPER_ADMIN', now())",
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'OWNER', now())",
        "INSERT INTO core.person (id, email, role, created_at, set_up_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'SUPER_ADMIN', now(), now())",
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'SUPER_ADMIN', now()),"
            + " (gen_random_uuid(), 'c@b.example', 'SUPER_ADMIN', now())",
        "INSERT INTO core.history VALUES"
            + " (gen_random_uuid(), 'SIGNED_IN', now(), 'PERSON', NULL, NULL, '{}')",
        "INSERT INTO core.history VALUES"
            + " (gen_random_uuid(), 'robin@b.example', now(), 'VISITOR', NULL, NULL, '{}')",
        "INSERT INTO core.recovery_code (person_id, code_hash, set_id, made_at)"
            + " VALUES (gen_random_uuid(), 'plain', gen_random_uuid(), now())",
        "INSERT INTO core.recovery_code (person_id, code_hash, set_id, made_at, used_at)"
            + " VALUES (gen_random_uuid(), sha256('a'), gen_random_uuid(), now(), now())",
        "INSERT INTO core.remembered_computer"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), sha256('a'), now(), now())",
        "INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, step)"
            + " VALUES (gen_random_uuid(), sha256('a'), gen_random_uuid(), now(),"
            + " now() + interval '1 hour', 'OTHER')"
      })
  void theDatabaseRefusesInvalidValues(String statement) {
    var owner = new Transactions(helper.ownerDatabase());
    assertThatThrownBy(() -> run(owner, statement))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).startsWith("23"));
  }

  @Test
  void aFailureUndoesTheWholeTransaction() {
    assertThatThrownBy(() ->
            transactions.run(connection -> {
              history.record(connection, HistoryEvent.SIGNED_OUT, Actor.VISITOR, null);
              throw new IllegalStateException("invented");
            }))
        .hasMessage("invented");
    assertThat(helper.history()).isEqualTo(List.of("SIGN_IN_REFUSED VISITOR"));
  }

  /** Not only exceptions: an Error, such as too little memory, undoes it too. */
  @Test
  void anErrorUndoesTheWholeTransaction() {
    assertThatThrownBy(() ->
            transactions.run(connection -> {
              history.record(connection, HistoryEvent.SIGNED_OUT, Actor.VISITOR, null);
              throw new AssertionError("invented");
            }))
        .isInstanceOf(AssertionError.class)
        .hasMessage("invented");
    assertThat(helper.history()).isEqualTo(List.of("SIGN_IN_REFUSED VISITOR"));
  }

  private void assertRefused(String statement) {
    assertThatThrownBy(() -> run(transactions, statement))
        .isInstanceOf(DatabaseException.class)
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
  }

  private static void run(Transactions transactions, String statement) {
    transactions.run(connection -> {
      try (var command = connection.createStatement()) {
        return command.execute(statement);
      }
    });
  }
}
