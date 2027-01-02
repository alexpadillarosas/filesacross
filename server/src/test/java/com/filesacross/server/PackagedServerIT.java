package com.filesacross.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.NoNulls;
import com.filesacross.server.testing.TestDatabase;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/** Starts the finished package as production does, with production settings (Q-34, Q-29). */
class PackagedServerIT {

  private static final String STAFF_HOST = "app.filesacross.com";
  private static final String VISITOR_HOST = "secure.filesacross.com";
  private static final String VERSION = "1.0.0-0123456789abcdef0123456789abcdef01234567";
  private static final Path PACKAGE =
      Path.of("target/quarkus-app/quarkus-run.jar").toAbsolutePath();
  private static final String APP_PASSWORD = "invented-password-of-the-app";
  private static final String MIGRATOR_PASSWORD = "invented-password-of-the-migrator";

  private static final String DISPOSAL_PASSWORD = "invented-password-of-the-deletion";

  @TempDir static Path folder;

  private static TestDatabase database;
  private static Process server;
  private static Path log;
  private static int port;

  @BeforeAll
  static void migrateAndStart() throws Exception {
    database = new TestDatabase().start();
    database.createRolesAgain(MIGRATOR_PASSWORD, APP_PASSWORD, DISPOSAL_PASSWORD);

    var output = folder.resolve("migrate.log");
    var migration = start(output, migrationSettings(), "migrate");
    assertThat(migration.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(migration.exitValue()).as(Files.readString(output)).isZero();

    try (var free = new ServerSocket(0)) {
      port = free.getLocalPort();
    }
    log = folder.resolve("server.log");
    server = start(log, production());
    waitUntil(() -> isStatus(200) || !server.isAlive());
    assertThat(isStatus(200)).as(Files.readString(log)).isTrue();
  }

  @AfterAll
  static void stop() throws InterruptedException {
    if (server != null) {
      server.destroy();
      server.waitFor(20, TimeUnit.SECONDS);
    }
    if (database != null) {
      database.close();
    }
  }

  @Test
  void answersOnlyOnTheRightAddress() {
    var running = get(STAFF_HOST, "/api/staff/status");
    assertThat(running.statusCode()).isEqualTo(200);
    assertThat(running.asString()).isEqualTo("{\"status\":\"running\"}");
    assertThat(running.header("FilesAcross-Version")).isEqualTo(VERSION);
    assertThat(get(VISITOR_HOST, "/api/visitor/status").statusCode()).isEqualTo(200);
    assertThat(get(VISITOR_HOST, "/api/staff/status").statusCode()).isEqualTo(404);
    assertThat(get("127.0.0.1:" + port, "/api/staff/status").statusCode()).isEqualTo(404);
    assertThat(get(STAFF_HOST, "/q/openapi").statusCode()).isEqualTo(404);
  }

  @Test
  void saysThereIsAProblemWhileTheDatabaseIsSilentAndRecovers() {
    database.freeze();
    try {
      assertProblem(STAFF_HOST, "/api/staff/status");
      assertProblem(VISITOR_HOST, "/api/visitor/status");
      // No thread may wait long for such a database.
      assertTimeout(Duration.ofSeconds(25), PackagedServerIT::assertProblemsWithTheAccount);
    } finally {
      database.unfreeze();
    }
    waitUntil(() -> isStatus(200));
    assertThat(isStatus(200)).isTrue();
  }

  private static void assertProblemsWithTheAccount() {
    assertProblem(
        staff()
            .body(Map.of("email", "a@clinic.example", "password", "invented", "code", "1"))
            .post("/api/staff/session"));
    assertProblem(staff().header("Cookie", "__Host-session=x").get("/api/staff/session"));
    assertProblem(staff().header("Cookie", "__Host-session=x").delete("/api/staff/session"));
    assertProblem(
        staff()
            .header("Cookie", "__Host-computer=0190c1a0-0000-7000-8000-00000000000a.x")
            .get("/api/staff/remembered-computers"));
    assertProblem(openSetUp("invented"));
    assertProblem(
        staff()
            .body(Map.of("token", "invented", "password", "invented", "code", "1"))
            .post("/api/staff/set-up/finish"));
  }

  private static void assertProblem(String host, String path) {
    var started = System.nanoTime();
    var answer = get(host, path);
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    assertProblem(answer);
  }

  private static void assertProblem(Response answer) {
    assertThat(answer.statusCode()).isEqualTo(503);
    assertThat(answer.contentType()).isEqualTo("application/problem+json");
    assertThat(answer.jsonPath().getString("code")).isEqualTo("database-unavailable");
  }

  @Test
  void usesTheFontsOfThePdfsOnceItHasStarted() {
    waitUntil(() -> logged().contains("The fonts of the PDFs can"));
    assertThat(logged())
        .contains("The fonts of the PDFs can be used")
        .doesNotContain("The fonts of the PDFs can't be used");
  }

  private static String logged() {
    try {
      return Files.readString(log);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Two would have the same classes, and it would be chance which one writes to the log. */
  @Test
  void holdsOneLibraryForTheLogOfThePdfs() throws IOException {
    try (var files = Files.list(PACKAGE.resolveSibling("lib/main"))) {
      assertThat(files.map(file -> file.getFileName().toString()))
          .filteredOn(name -> name.contains("commons-logging"))
          .hasSize(1)
          .allMatch(name -> name.contains("jboss"));
    }
  }

  @Test
  void logsJsonInUtcWithoutRequestDetails() throws IOException {
    get(STAFF_HOST, "/api/staff/invented-name?born=1980-02-03");

    var mapper = new ObjectMapper();
    var lines = Files.readAllLines(log);
    assertThat(lines).isNotEmpty();
    for (var line : lines) {
      assertThat(mapper.readTree(line).path("timestamp").asString()).matches(".*(Z|\\+00:00)");
      assertThat(line).doesNotContain("invented-name", "1980-02-03", APP_PASSWORD);
    }
  }

  @Test
  void doesNotStartWithUnsafeSettings() throws Exception {
    var settings = new HashMap<>(production());
    settings.remove("FILESACROSS_STAFF_ORIGIN");
    settings.put("FILESACROSS_VISITOR_ORIGIN", "https://secure.localhost");
    settings.put("FILESACROSS_DB_PASSWORD", TestDatabase.APP_PASSWORD);
    var output = folder.resolve("unsafe.log");

    var process = start(output, settings);

    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).isEqualTo(1);
    assertThat(Files.readString(output))
        .contains("FILESACROSS_STAFF_ORIGIN is missing")
        .contains("FILESACROSS_VISITOR_ORIGIN", "FILESACROSS_DB_PASSWORD")
        .doesNotContain("secure.localhost", TestDatabase.APP_PASSWORD);
  }

  /** Each of these is a place where Quarkus looks for settings by itself. */
  @Test
  void doesNotStartWhenAFileCouldReplaceACheckedSetting() throws Exception {
    var setting = "quarkus.datasource.username=" + TestDatabase.MIGRATOR + "\n";
    var withEnv = Files.createDirectory(folder.resolve("with-env"));
    Files.writeString(withEnv.resolve(".env"), setting);
    var withConfig = Files.createDirectory(folder.resolve("with-config"));
    Files.createDirectory(withConfig.resolve("config"));
    var file = withConfig.resolve("config/application.properties");
    Files.writeString(file, setting);
    var withLocations = new HashMap<>(production());
    withLocations.put("QUARKUS_CONFIG_LOCATIONS", file.toString());

    assertRefuses(withEnv, production(), ".env must not exist");
    assertRefuses(withConfig, production(), "config/application.properties must not exist");
    assertRefuses(folder, withLocations, "QUARKUS_CONFIG_LOCATIONS must not be set");
  }

  /** Nobody opens public pages in production before everything behind them exists. */
  @Test
  void productionHasNoPublicPages() throws Exception {
    var open = new HashMap<>(production());
    open.put("FILESACROSS_PUBLIC_PAGES", "open");
    assertRefuses(folder, open, "FILESACROSS_PUBLIC_PAGES must be empty");

    // Nor does one open that is on in the database, of a practice that could have one elsewhere.
    var practice = "0190c1a0-0000-7000-8000-0000000000d1";
    try (var connection = database.asAdministrator();
        var change = connection.createStatement()) {
      change.execute(
          """
          INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, time_zone)
          VALUES ('%1$s', 'B', 'B', '48999999902', gen_random_uuid(), now(), 'Australia/Sydney');
          INSERT INTO core.practice_product (practice_id, product, switched_on)
          VALUES ('%1$s', 'TRANSFERS', true);
          INSERT INTO core.person (id, email, role, created_at, practice_id)
          VALUES ('%1$s', 'lee@clinic.example', 'PRACTICE_ADMIN', now(), '%1$s');
          INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)
          SELECT id, identity_version, name, abn, '0255501199', 'checked@clinic.example', id
          FROM core.practice WHERE id = '%1$s';
          INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at, register_name,
            listing, practice_admin_id, admin_name, admin_email, practice_id)
          VALUES ('%1$s', 'ABN', '%1$s', now(), 'B', NULL, NULL, NULL, NULL, '%1$s'),
            ('%1$s', 'LISTING', '%1$s', now(), NULL, 'https://listing.example/b', NULL, NULL, NULL,
              '%1$s'),
            ('%1$s', 'CALL', '%1$s', now(), NULL, NULL, '%1$s', 'B', 'lee@clinic.example', '%1$s');
          INSERT INTO core.public_page (id, practice_id, is_on, switched_at)
          VALUES ('%1$s', '%1$s', true, now());
          INSERT INTO core.public_page_address (address, page_id, practice_id, added_at)
          VALUES ('invented-packaged-clinic', '%1$s', '%1$s', now())\
          """
              .formatted(practice));
    }
    var on = openPage("invented-packaged-clinic");
    var invented = openPage("nobody-has-this-one");
    assertThat(on.statusCode()).isEqualTo(404);
    assertThat(on.asString()).contains("page-not-available").isEqualTo(invented.asString());
    assertThat(invented.statusCode()).isEqualTo(404);
    assertThat(on.getHeaders().getValues("Set-Cookie")).isEmpty();
  }

  private static Response openPage(String address) {
    return RestAssured.given()
        .filter(new NoNulls())
        .baseUri("http://127.0.0.1")
        .port(port)
        .header("Host", VISITOR_HOST)
        .header("Origin", "https://" + VISITOR_HOST)
        .contentType("application/json")
        .body(Map.of("address", address))
        .post("/api/visitor/public-pages/open");
  }

  private static void assertRefuses(Path startFolder, Map<String, String> settings, String reason)
      throws Exception {
    var output = Files.createTempFile(folder, "refused", ".log");
    var process = startIn(startFolder, output, settings);

    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).isEqualTo(1);
    assertThat(Files.readString(output)).contains(reason).doesNotContain("Listening on");
  }

  @Test
  void aFailedMigrationSaysSoWithoutConnectionDetails() throws Exception {
    var settings = new HashMap<>(migrationSettings());
    settings.put("FILESACROSS_MIGRATION_DB_PASSWORD", "invented-but-wrong-password");
    var output = folder.resolve("failed-migration.log");

    var process = start(output, settings, "migrate");

    assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).isEqualTo(1);
    assertThat(Files.readString(output))
        .contains("The database structure could not be updated", "SQLSTATE 28P01")
        .doesNotContain("jdbc:", "invented-but-wrong-password", TestDatabase.MIGRATOR)
        .doesNotContain(database.url().replaceAll(".*//([^/]+)/.*", "$1"));
  }

  /** What it deletes is in DisposalTest. */
  @Test
  void thePrivateCommandDeletesWithItsOwnRoleOnly() throws Exception {
    var settings = new HashMap<String, String>();
    settings.put("FILESACROSS_DB_URL", database.url());
    settings.put("FILESACROSS_DISPOSAL_DB_USER", TestDatabase.DISPOSAL);
    settings.put("FILESACROSS_DISPOSAL_DB_PASSWORD", DISPOSAL_PASSWORD);
    assertThat(dispose(settings, 0)).contains("Deleted unsigned requests: 0.");

    // Somebody must look at this one: it is due, but was closed only now.
    var request = "0190c1a0-0000-7000-8000-0000000000c1";
    try (var connection = database.asAdministrator();
        var change = connection.createStatement()) {
      change.execute(
          """
          INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, time_zone)
          VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now(), 'Australia/Sydney');
          INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
          VALUES ('%1$s', 'A', 'B', 'NSW', '0255501234', 'https://a.example', false);
          INSERT INTO core.person (id, email, role, created_at, practice_id)
          VALUES ('0190c1a0-0000-7000-8000-0000000000c2', 'kim@clinic.example', 'STAFF', now(), '%1$s');
          INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_phone,
            someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
          VALUES ('%1$s', 'A', '1970-01-01', '0491570006', false, gen_random_uuid(),
            '0190c1a0-0000-7000-8000-0000000000c2', now(), '%1$s');
          INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
            created_at, practice_id)
          VALUES ('%1$s', '%1$s', '%1$s', 'QQQ-QQQ', 'WAITING_FOR_SIGNATURE', now(), now(), '%1$s');
          UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN',
            delete_at = '2020-01-01'\
          """
              .formatted(request));
    }
    assertThat(dispose(settings, 1))
        .contains("Request " + request + " was not deleted", "Deleted unsigned requests: 0.");

    settings.put("FILESACROSS_DISPOSAL_DB_PASSWORD", "invented-but-wrong-password");
    assertThat(dispose(settings, 1))
        .contains("Nothing could be deleted", "SQLSTATE 28P01")
        .doesNotContain("jdbc:", "invented-but-wrong-password");

    settings.put("FILESACROSS_DISPOSAL_DB_USER", TestDatabase.MIGRATOR);
    settings.put("FILESACROSS_DISPOSAL_DB_PASSWORD", MIGRATOR_PASSWORD);
    assertThat(dispose(settings, 1))
        .contains("FILESACROSS_DISPOSAL_DB_USER must be filesacross_disposal");
  }

  private static String dispose(Map<String, String> settings, int expected) throws Exception {
    var output = Files.createTempFile(folder, "dispose", ".log");
    var process = start(output, settings, "dispose");
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).as(Files.readString(output)).isEqualTo(expected);
    return Files.readString(output);
  }

  @Test
  void otherComputersCannotConnect() throws IOException {
    try (var here = new Socket()) {
      here.connect(new InetSocketAddress("127.0.0.1", port), 2000);
    }

    var outside =
        NetworkInterface.networkInterfaces()
            .flatMap(NetworkInterface::inetAddresses)
            .filter(address -> address instanceof Inet4Address && !address.isLoopbackAddress())
            .toList();
    assertThat(outside).as("network addresses of this computer").isNotEmpty();
    for (var address : outside) {
      assertThatThrownBy(
              () -> {
                try (var socket = new Socket()) {
                  socket.connect(new InetSocketAddress(address, port), 2000);
                }
              })
          .isInstanceOf(IOException.class);
    }
  }

  /** Production encrypts only with AWS KMS, which isn't here. The rest of the way is real. */
  @Test
  void thePrivateCommandMakesALinkThatOnlyItsTerminalShows() throws Exception {
    var email = KnownSecrets.remember("packaged.invented@clinic.example");
    var typed = Files.writeString(folder.resolve("typed"), email + "\n");

    var first = tokenOf(account(typed));
    assertThat(openSetUp(first).statusCode()).isEqualTo(503);
    var second = tokenOf(account(typed, "--reset"));
    assertThat(openSetUp(first).statusCode()).isEqualTo(403);
    assertThat(openSetUp(second).statusCode()).isEqualTo(503);

    assertThat(Files.readString(log)).doesNotContain(first, second, email);
  }

  private static String tokenOf(Path output) throws IOException {
    var link =
        Pattern.compile("https://" + STAFF_HOST + "/set-up#([\\w-]{43})\\s")
            .matcher(Files.readString(output));
    assertThat(link.find()).as("a link in the terminal").isTrue();
    return KnownSecrets.remember(link.group(1));
  }

  private static Path account(Path typed, String... options) throws Exception {
    var settings = new HashMap<>(migrationSettings());
    settings.put("FILESACROSS_STAFF_ORIGIN", "https://" + STAFF_HOST);
    var output = Files.createTempFile(folder, "account", ".txt");
    var arguments = new ArrayList<>(List.of("account"));
    arguments.addAll(List.of(options));
    var process =
        builder(Path.of("."), output, settings, arguments.toArray(String[]::new))
            .redirectInput(typed.toFile())
            .start();
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).isZero();
    return output;
  }

  private static Response openSetUp(String token) {
    return staff().body(Map.of("token", token)).post("/api/staff/set-up/open");
  }

  private static RequestSpecification staff() {
    return RestAssured.given()
        .filter(new NoNulls())
        .baseUri("http://127.0.0.1")
        .port(port)
        .header("Host", STAFF_HOST)
        .header("Origin", "https://" + STAFF_HOST)
        .contentType("application/json");
  }

  @Test
  void refusesAnUnknownCommand() throws Exception {
    for (var command : List.of("migrate-everything", "account --everything", "account --reset x")) {
      var process = start(folder.resolve("unknown.log"), production(), command.split(" "));

      assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
      assertThat(process.exitValue()).isEqualTo(1);
    }
  }

  private static Map<String, String> migrationSettings() {
    return Map.of(
        "FILESACROSS_DB_URL",
        database.url(),
        "FILESACROSS_MIGRATION_DB_USER",
        TestDatabase.MIGRATOR,
        "FILESACROSS_MIGRATION_DB_PASSWORD",
        MIGRATOR_PASSWORD);
  }

  private static Map<String, String> production() {
    var settings =
        new HashMap<>(
            Map.of(
                "FILESACROSS_HTTP_PORT",
                Integer.toString(port),
                "FILESACROSS_STAFF_ORIGIN",
                "https://" + STAFF_HOST,
                "FILESACROSS_VISITOR_ORIGIN",
                "https://" + VISITOR_HOST,
                "FILESACROSS_DB_URL",
                database.url(),
                "FILESACROSS_DB_USER",
                TestDatabase.APP,
                "FILESACROSS_DB_PASSWORD",
                APP_PASSWORD,
                // The computer's own time zone must not matter.
                "TZ",
                "Australia/Sydney"));
    settings.put("FILESACROSS_VERSION", VERSION);
    settings.put("FILESACROSS_AUTHENTICATOR_KEY", "aws-kms");
    settings.put("FILESACROSS_EMAIL", "aws-ses");
    settings.put("FILESACROSS_LINK_KEY_VERSION", "1");
    settings.put("FILESACROSS_LINK_KEY", "InventedKey".repeat(5));
    settings.put("FILESACROSS_FILES", "aws-s3");
    settings.put("FILESACROSS_SENDING_ADDRESS", "no-reply@filesacross.com");
    return settings;
  }

  private static Process start(Path output, Map<String, String> settings, String... arguments)
      throws IOException {
    return startIn(Path.of("."), output, settings, arguments);
  }

  private static Process startIn(
      Path startFolder, Path output, Map<String, String> settings, String... arguments)
      throws IOException {
    return builder(startFolder, output, settings, arguments).start();
  }

  static ProcessBuilder builder(
      Path startFolder, Path output, Map<String, String> settings, String... arguments) {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                PACKAGE.toString()));
    command.addAll(List.of(arguments));
    var builder =
        new ProcessBuilder(command)
            .directory(startFolder.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile());
    builder.environment().keySet().removeIf(name -> name.matches("(FILESACROSS|QUARKUS)_.*"));
    builder.environment().putAll(settings);
    return builder;
  }

  private static Response get(String host, String path) {
    return RestAssured.given()
        .filter(new NoNulls())
        .baseUri("http://127.0.0.1")
        .port(port)
        .header("Host", host)
        .get(path);
  }

  private static boolean isStatus(int expected) {
    try {
      return get(STAFF_HOST, "/api/staff/status").statusCode() == expected;
    } catch (Exception e) {
      return false; // not listening yet
    }
  }

  private static void waitUntil(BooleanSupplier condition) {
    var limit = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean() && System.nanoTime() < limit) {
      try {
        Thread.sleep(200);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }
}
