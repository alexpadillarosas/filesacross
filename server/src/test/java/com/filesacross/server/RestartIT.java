package com.filesacross.server;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestDatabase;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the server does by itself, also with an email that waits when it is killed. It is the
 * finished package with its own schedule, and the development settings: production would really
 * send.
 */
class RestartIT {

  private static final String GUEST = KnownSecrets.remember("restart.guest@clinic.example");
  private static final String SESSION = KnownSecrets.remember("invented-session-of-the-restart");

  @TempDir Path folder;

  private TestDatabase database;
  private Process server;
  private int port;

  @BeforeEach
  void aPracticeAndTheSuperAdmin() throws Exception {
    database = new TestDatabase().start().migrate();
    execute(
        """
        INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
          VALUES (gen_random_uuid(), 'Invented Practice', 'Invented Practice', '47999999901', gen_random_uuid(), now());
        INSERT INTO core.person (id, email, role, created_at)
          VALUES (gen_random_uuid(), 'restart.invented@clinic.example', 'SUPER_ADMIN', now());
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at)
          SELECT gen_random_uuid(), sha256('%s'), id, now(), now() + interval '1 hour'
          FROM core.person\
        """
            .formatted(SESSION));
    try (var free = new ServerSocket(0)) {
      port = free.getLocalPort();
    }
  }

  @AfterEach
  void stop() throws InterruptedException {
    if (server != null) {
      server.destroyForcibly().waitFor(20, TimeUnit.SECONDS);
    }
    database.close();
  }

  @Test
  void anEmailThatWaitsIsSentAfterTheRestart() throws Exception {
    var sent = folder.resolve("emails");
    // No email can be recorded inside a file, so each try fails.
    var firstLog = start(Files.createFile(folder.resolve("blocked")).resolve("emails"));
    var practice = ask("SELECT id FROM core.practice").getFirst();
    call(
            "/api/staff/practices/" + practice + "/invitations",
            Map.of("form", UUID.randomUUID(), "name", "Restart Guest", "email", GUEST))
        .then()
        .statusCode(200);
    waitUntil(() -> ask("SELECT tries FROM core.email").equals(List.of("1")));
    // Encrypted while it waits.
    assertThat(
            ask(
                """
                SELECT concat_ws(' ', state, position('join' IN closed_link) > 0,
                  body LIKE '%/join%') FROM core.email\
                """))
        .containsExactly("WAITING f f");

    server.destroyForcibly().waitFor(20, TimeUnit.SECONDS);
    // Instead of waiting until the next try is due.
    execute("UPDATE core.email SET due_at = now()");
    var secondLog = start(sent);

    waitUntil(() -> ask("SELECT state FROM core.email").equals(List.of("SENT")));
    assertThat(ask("SELECT concat_ws(' ', recipient, subject, body, closed_link) FROM core.email"))
        .containsExactly("");
    var email = SentEmails.in(sent).getFirst();
    assertThat(SentEmails.in(sent)).hasSize(1);
    assertThat(email.to()).isEqualTo(GUEST);
    var token = SentEmails.tokenIn(email);
    call("/api/staff/set-up/open", Map.of("token", token)).then().statusCode(200);
    for (var log : List.of(firstLog, secondLog)) {
      assertThat(Files.readString(log)).doesNotContain(GUEST, token, "Restart Guest");
    }
  }

  /** Nobody asks for it: the schedule of the started server does it. */
  @Test
  void whatIsOverIsRemovedByItself() throws Exception {
    execute(
        """
        INSERT INTO core.person (id, email, role, created_at, practice_id)
        SELECT gen_random_uuid(), 'over.invented@clinic.example', 'STAFF', now(), id
        FROM core.practice;
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, practice_id)
        SELECT gen_random_uuid(), sha256('over in a practice'), id, now() - interval '2 hours',
          now() - interval '1 hour', practice_id
        FROM core.person WHERE practice_id IS NOT NULL\
        """);

    start(folder.resolve("emails"));

    waitUntil(() ->
        ask("SELECT type FROM core.job WHERE done_at IS NOT NULL").equals(List.of("CLEAN_UP")));
    assertThat(ask("SELECT count(*) FROM core.session WHERE practice_id IS NOT NULL"))
        .containsExactly("0");
  }

  private Path start(Path emails) throws Exception {
    var settings =
        new HashMap<>(
            Map.of(
                "QUARKUS_PROFILE",
                "dev",
                "FILESACROSS_HTTP_PORT",
                Integer.toString(port),
                "FILESACROSS_STAFF_ORIGIN",
                STAFF_ORIGIN,
                "FILESACROSS_VISITOR_ORIGIN",
                Sites.VISITOR_ORIGIN,
                "FILESACROSS_DB_URL",
                database.url(),
                "FILESACROSS_DB_USER",
                TestDatabase.APP,
                "FILESACROSS_DB_PASSWORD",
                TestDatabase.APP_PASSWORD,
                "FILESACROSS_AUTHENTICATOR_KEY",
                "dev-only-authenticator-key",
                "FILESACROSS_EMAIL",
                emails.toString(),
                "FILESACROSS_SENDING_ADDRESS",
                SentEmails.FROM));
    settings.put("FILESACROSS_LINK_KEY_VERSION", "1");
    settings.put("FILESACROSS_LINK_KEY", "dev-only-link-key");
    settings.put("FILESACROSS_FILES", folder.resolve("files").toString());
    var log = Files.createTempFile(folder, "server", ".log");
    server = PackagedServerIT.builder(Path.of("."), log, settings).start();
    waitUntil(this::isRunning);
    return log;
  }

  private boolean isRunning() {
    try {
      return RestAssured.given()
              .port(port)
              .header("Host", STAFF_HOST)
              .get("/api/staff/status")
              .statusCode()
          == 200;
    } catch (Exception e) {
      return false; // not listening yet
    }
  }

  private Response call(String path, Map<String, ?> body) {
    return RestAssured.given()
        .port(port)
        .header("Host", STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("Cookie", "__Host-session=" + SESSION)
        .contentType("application/json")
        .body(body)
        .post(path);
  }

  private void execute(String sql) throws SQLException {
    try (var connection = database.asAdministrator();
        var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private List<String> ask(String sql) throws SQLException {
    try (var connection = database.asAdministrator();
        var statement = connection.createStatement();
        var answer = statement.executeQuery(sql)) {
      var rows = new ArrayList<String>();
      while (answer.next()) {
        rows.add(answer.getString(1));
      }
      return rows;
    }
  }

  private static void waitUntil(Callable<Boolean> condition) throws Exception {
    var limit = System.nanoTime() + Duration.ofSeconds(60).toNanos();
    while (!condition.call()) {
      if (System.nanoTime() > limit) {
        throw new IOException("It never happened");
      }
      Thread.sleep(200);
    }
  }
}
