package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.SuperAdminAccount;
import com.filesacross.server.web.CallsOfVisitors;
import io.restassured.response.Response;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.postgresql.ds.PGSimpleDataSource;

/** One invented Super Admin, and the calls that a browser makes. */
@ApplicationScoped
public class SignInHelper {

  public static final String EMAIL = remember("robin.invented@clinic.example");
  public static final String PASSWORD = remember("invented horse battery");
  public static final String WRONG_PASSWORD = remember("invented wrong password");
  public static final String COOKIE = "__Host-session";
  public static final String COMPUTER = "__Host-computer";
  public static final String VISITOR = "__Host-visitor";

  /** Before the ID of the public page. */
  public static final String PAGE_VISIT = "__Host-page-visit-";

  /** Before the ID of the link. */
  public static final String LINK_VISIT = "__Host-link-visit-";

  /** As above. */
  public static final String LINK_REMEMBERED = "__Host-link-remembered-";

  public static final String LINK_BROWSER = "__Host-link-browser";

  /** The start of a time step of authenticator codes. */
  public static final Instant START = Instant.parse("2026-12-24T01:00:00Z");

  /**
   * Everything that a test can leave behind. The database refuses this list when one is missing.
   */
  private static final List<String> TABLES =
      List.of(
          "core.person",
          "core.set_up_link",
          "core.session",
          "core.sign_in_try",
          "core.setting",
          "core.recovery_code",
          "core.remembered_computer",
          "core.practice",
          "core.practice_product",
          "core.invitation",
          "core.email",
          "core.job",
          "core.reply_inbox",
          "core.access_code",
          "core.practice_identity",
          "core.practice_check",
          "core.practice_stop",
          "core.reset_call",
          "core.setting_for_open_work",
          "core.email_wording",
          "core.practice_help",
          "core.practice_setting",
          "core.practice_setting_for_open_work",
          "core.access_grant",
          "core.visitor_session",
          "core.link_visit",
          "core.remembered_browser",
          "core.link_try",
          "core.network_try",
          "core.reference_try",
          "core.passkey",
          "core.passkey_challenge",
          "core.stored_file",
          "core.outside_entry",
          "core.incoming_file",
          "core.incoming_part",
          "core.upload_start",
          "core.refused_file",
          "core.scan_alert",
          "core.file_alert",
          "core.public_page",
          "core.public_page_address",
          "core.page_visit",
          "core.page_search_count",
          "core.page_try",
          "core.page_code",
          "core.page_confirmation",
          "core.invitation_answer",
          "transfers.directory_entry",
          "transfers.directory_addition",
          "transfers.directory_address",
          "transfers.directory_call",
          "transfers.address_change",
          "transfers.past_hold",
          "transfers.stopped_mailbox",
          "transfers.signing_pack",
          "transfers.typed_recipient",
          "transfers.request",
          "transfers.request_opening",
          "transfers.request_answer",
          "transfers.request_sending",
          "transfers.renewed_mark",
          "transfers.delivery",
          "transfers.file_confirmation",
          "transfers.receipt",
          "transfers.request_note",
          "transfers.request_note_deletion",
          "transfers.request_reminder",
          "transfers.signed_form",
          "transfers.signer",
          "transfers.signer_check",
          "transfers.paper_signer_check",
          "transfers.paper_form",
          "transfers.paper_print",
          "transfers.patient_check",
          "transfers.signed_recipient",
          "transfers.form_email",
          "transfers.form_spam_report",
          "transfers.call_again",
          "transfers.patient_call",
          "transfers.files_asked",
          "transfers.blocked_file",
          "transfers.files_blocked");

  /**
   * After so many tests, the tables are made new. In between only their rows go, because most are
   * empty, and making sixty new ones takes longer than most tests.
   */
  private static final int TESTS_WITH_THE_SAME_TABLES = 50;

  private final AtomicInteger addresses = new AtomicInteger();

  @ConfigProperty(name = "filesacross.db.url")
  String url;

  private final TestClock clock;
  private final CallsOfVisitors calls;
  private Connection administrator;
  private int timesEmptied;

  SignInHelper(TestClock clock, CallsOfVisitors calls) {
    this.clock = clock;
    this.calls = calls;
  }

  /** An empty system at a fixed time. */
  public void startEmpty() {
    emptyTables();
    asAdministrator("UPDATE core.outside_counter SET last_number = 0");
    SentEmails.clear();
    StoredFiles.clear();
    OutsideFiles.clear();
    clock.stopAt(START);
    calls.forget();
  }

  /**
   * The same, ten years later. The database refuses a stop that began before its own time, which no
   * test can stop, so a test that presses the real button needs a time that hasn't come yet.
   */
  public void startEmptyLater() {
    startEmpty();
    clock.stopAt(START.atOffset(ZoneOffset.UTC).plusYears(10).toInstant());
  }

  /**
   * For a test that measures time: the next start makes all tables new, so that nothing of the
   * tests before it can make the database slower or faster.
   */
  public synchronized void makeTablesNew() {
    timesEmptied = 0;
  }

  private synchronized void emptyTables() {
    var isMadeNew = timesEmptied++ % TESTS_WITH_THE_SAME_TABLES == 0;
    empty(TABLES, isMadeNew);
    // By itself, because work that has written there can still need one of the others.
    empty(List.of("core.history"), isMadeNew);
  }

  /** Both ways wait for whatever still works with one of them, and let nothing begin meanwhile. */
  private void empty(List<String> tables, boolean isMadeNew) {
    var all = String.join(", ", tables);
    if (isMadeNew) {
      asAdministrator("TRUNCATE " + all);
      return;
    }
    // The rules of the product let nobody delete most of these rows, and TRUNCATE doesn't ask them.
    asAdministrator(
        """
        DO $$ BEGIN
          SET LOCAL session_replication_role = replica;
          LOCK TABLE %s IN ACCESS EXCLUSIVE MODE;
          %s
        END $$\
        """
            .formatted(
                all,
                tables.stream()
                    .map(table -> "DELETE FROM " + table + ";")
                    .collect(Collectors.joining("\n  "))));
  }

  /** With the role that owns the tables. */
  public PGSimpleDataSource ownerDatabase() {
    return databaseOf(TestDatabase.MIGRATOR, TestDatabase.MIGRATOR_PASSWORD);
  }

  /** With the role that sees every row. */
  public PGSimpleDataSource administratorDatabase() {
    return databaseOf(TestDatabase.ADMINISTRATOR, TestDatabase.ADMINISTRATOR_PASSWORD);
  }

  /** With the role that only deletes what was never signed. */
  public PGSimpleDataSource disposalDatabase() {
    return databaseOf(TestDatabase.DISPOSAL, TestDatabase.DISPOSAL_PASSWORD);
  }

  private PGSimpleDataSource databaseOf(String user, String password) {
    var database = new PGSimpleDataSource();
    database.setUrl(url);
    database.setUser(user);
    database.setPassword(password);
    return database;
  }

  /** What the private command does. */
  public SuperAdminAccount command() {
    return new SuperAdminAccount(
        new Transactions(ownerDatabase()), new Gate(), new History(clock), clock);
  }

  public String newLink() {
    return remember(
        command().create(new Caller.ServerCommand(), EmailAddress.of(EMAIL).orElseThrow()).token());
  }

  public String reset() {
    return remember(command().reset(new Caller.ServerCommand()).token());
  }

  /**
   * Finishes the set-up with the code of now, which is used up then. Nobody saves recovery codes.
   */
  public AuthenticatorApp finishSetUp(String token) {
    var app = open(token);
    sessionIn(finish(token, PASSWORD, app.codeAt(clock.instant())));
    return app;
  }

  /** Signed out, with recovery codes, and at a moment when a new code can be used. */
  public record Account(AuthenticatorApp app, List<String> recoveryCodes) {}

  public Account accountWithCodes() {
    return accountWithCodes(newLink());
  }

  /**
   * @param token of a set-up link
   */
  public Account accountWithCodes(String token) {
    var app = open(token);
    var session = sessionIn(finish(token, PASSWORD, app.codeAt(clock.instant())));
    var made = firstCodes(session);
    signOut(sessionIn(confirm(session, made))).then().statusCode(204);
    clock.forward(java.time.Duration.ofSeconds(30));
    return new Account(app, codesIn(made));
  }

  public AuthenticatorApp account() {
    return accountWithCodes().app();
  }

  /** The token of the session that a good answer starts. */
  public static String sessionIn(Response answer) {
    answer.then().statusCode(204);
    return remember(answer.getCookie(COOKIE));
  }

  public Response firstCodes(String session) {
    return postIn(session, "/api/staff/recovery-codes/first", "{}");
  }

  public Response newCodes(String session, String password, String code) {
    return postIn(session, "/api/staff/recovery-codes", Map.of("password", password, "code", code));
  }

  /**
   * @param made the answer with the codes that were saved
   */
  public Response confirm(String session, Response made) {
    return postIn(
        session,
        "/api/staff/recovery-codes/saved",
        Map.of("set", made.jsonPath().getString("set")));
  }

  public AuthenticatorApp openNewApp(String session) {
    var answer = postIn(session, "/api/staff/new-app/open", "{}");
    answer.then().statusCode(200);
    return new AuthenticatorApp(remember(answer.jsonPath().getString("key")));
  }

  public Response finishNewApp(String session, String code) {
    return postIn(session, "/api/staff/new-app/finish", Map.of("code", code));
  }

  public boolean isRemembered(String computer) {
    var answer =
        Sites.on(STAFF_HOST)
            .header("Cookie", COMPUTER + "=" + computer)
            .get("/api/staff/remembered-computers");
    answer.then().statusCode(200);
    return answer.jsonPath().getBoolean("remembered");
  }

  public Response forgetComputers(String session) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("Cookie", COOKIE + "=" + session)
        .delete("/api/staff/remembered-computers");
  }

  /** What the session may do now, or its end. */
  public String stateOf(String session) {
    var answer = session(session);
    return answer.statusCode() == 401 ? "ENDED" : answer.jsonPath().getString("state");
  }

  public static List<String> codesIn(Response made) {
    made.then().statusCode(200);
    List<String> codes = made.jsonPath().getList("codes");
    codes.forEach(code -> {
      remember(code);
      remember(code.replace("-", ""));
    });
    return codes;
  }

  public AuthenticatorApp open(String token) {
    var answer = post("/api/staff/set-up/open", Map.of("token", token));
    answer.then().statusCode(200);
    return new AuthenticatorApp(remember(answer.jsonPath().getString("key")));
  }

  public Response finish(String token, String password, String code) {
    return post(
        "/api/staff/set-up/finish", Map.of("token", token, "password", password, "code", code));
  }

  /** From another address each time, so that only the account can be locked. */
  public Response signIn(String email, String password, String code) {
    return signInFrom(otherAddress(), email, password, code);
  }

  public String otherAddress() {
    var number = addresses.incrementAndGet();
    return "198.18." + number / 256 % 256 + "." + number % 256;
  }

  public Response signInFrom(String address, String email, String password, String code) {
    var body = new HashMap<String, Object>();
    body.put("email", email);
    body.put("password", password);
    body.put("code", code);
    return signInWith(address, null, body);
  }

  /** With a recovery code instead of a code. */
  public Response recover(String recoveryCode) {
    return signInWith(
        otherAddress(),
        null,
        Map.of("email", EMAIL, "password", PASSWORD, "recoveryCode", recoveryCode));
  }

  /** With "Remember this computer". Gives the token of the computer. */
  public String rememberComputer(AuthenticatorApp app) {
    return rememberComputer(EMAIL, app);
  }

  public String rememberComputer(String email, AuthenticatorApp app) {
    var answer =
        signInWith(
            otherAddress(),
            null,
            Map.of(
                "email",
                email,
                "password",
                PASSWORD,
                "code",
                app.codeAt(clock.instant()),
                "remember",
                true));
    answer.then().statusCode(204);
    return remember(answer.getCookie(COMPUTER));
  }

  /** With the password only, on a computer that holds this token. */
  public Response signInOn(String computer, String email, String password) {
    return signInWith(
        otherAddress(), COMPUTER + "=" + computer, Map.of("email", email, "password", password));
  }

  /**
   * @param cookies of the browser, or null
   */
  public Response signInWith(String address, String cookies, Map<String, ?> body) {
    var request =
        Sites.on(STAFF_HOST)
            .header("Origin", STAFF_ORIGIN)
            .header("X-Forwarded-For", address)
            .contentType("application/json")
            .body(body);
    return (cookies == null ? request : request.header("Cookie", cookies))
        .post("/api/staff/session");
  }

  /** The token of a new session. */
  public String signedIn(AuthenticatorApp app) {
    return sessionIn(signIn(EMAIL, PASSWORD, app.codeAt(clock.instant())));
  }

  public Response session(String token) {
    return Sites.on(STAFF_HOST).header("Cookie", COOKIE + "=" + token).get("/api/staff/session");
  }

  public Response signOut(String token) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("Cookie", COOKIE + "=" + token)
        .delete("/api/staff/session");
  }

  public static Response post(String path, Object body) {
    return postIn("", path, body);
  }

  /** In a session. */
  public static Response getIn(String session, String path) {
    return Sites.on(STAFF_HOST).header("Cookie", COOKIE + "=" + session).get(path);
  }

  public static Response deleteIn(String session, String path) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("Cookie", COOKIE + "=" + session)
        .delete(path);
  }

  /** In a session. */
  public static Response postIn(String session, String path, Object body) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("Cookie", COOKIE + "=" + session)
        .contentType("application/json")
        .body(body)
        .post(path);
  }

  /** The Super Admin of this session begins to act in a practice. Gives the ID of the entry. */
  public static String startHelping(String session, UUID practice) {
    var answer = postIn(session, "/api/staff/practices/%s/help".formatted(practice), "{}");
    answer.then().statusCode(200);
    return answer.jsonPath().getString("entry");
  }

  /**
   * As the tab that says with the header that the Super Admin acts in a practice.
   *
   * @param body or null
   */
  public static Response callHelping(
      String session, String entry, String method, String path, Object body) {
    var request =
        Sites.on(STAFF_HOST)
            .header("Origin", STAFF_ORIGIN)
            .header("Cookie", COOKIE + "=" + session)
            .header("FilesAcross-Help", entry)
            .contentType("application/json");
    return (body == null ? request : request.body(body)).request(method, path);
  }

  /**
   * Starts each work while another transaction holds what the statement locks, the next one only
   * when the one before waits. Then lets go, and gives the results in the same order.
   */
  @SafeVarargs
  public final <T> List<Future<T>> whileLocked(String sql, Callable<T>... works) throws Exception {
    var list = new ArrayList<Callable<T>>();
    for (var work : works) {
      list.add(work);
    }
    return whileLocked(sql, list, () -> {}, false);
  }

  /** Does something else while one work waits for what the statement locks. Gives its result. */
  public <T> T whileOneWaits(String sql, Callable<T> work, Runnable then) throws Exception {
    return whileLocked(sql, List.of(work), then, false).getFirst().get();
  }

  /** Does something else while all works wait for what the statement locks. Gives their results. */
  public <T> List<Future<T>> whileAllWait(String sql, List<Callable<T>> works, Runnable then)
      throws Exception {
    return whileLocked(sql, works, then, false);
  }

  /** Does everything while another transaction holds what the statement locks. */
  public void whileHeld(String sql, Runnable work) throws SQLException {
    try (var connection = administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(sql);
      work.run();
      connection.rollback();
    }
  }

  /** The statement changes something that one work waits for, and counts from then on. */
  public <T> T whileItChanges(String sql, Callable<T> work) throws Exception {
    return whileLocked(sql, List.of(work), () -> {}, true).getFirst().get();
  }

  /** Shortens the time of a link. A trigger refuses that, so it happens behind its back. */
  public static String endingLink() {
    return """
    SET session_replication_role = replica;
    UPDATE core.access_grant SET expires_at = made_at + interval '1 second'
      WHERE purpose = 'UPLOAD';
    SET session_replication_role = DEFAULT\
    """;
  }

  /** The same, and nothing was begun before its end that could still be finished. */
  public static String endedLink() {
    return """
    SET session_replication_role = replica;
    UPDATE core.access_grant SET made_at = made_at - interval '1 hour',
      expires_at = made_at - interval '1 minute' WHERE purpose = 'UPLOAD';
    SET session_replication_role = DEFAULT\
    """;
  }

  private <T> List<Future<T>> whileLocked(
      String sql, List<Callable<T>> works, Runnable then, boolean keeps) throws Exception {
    var running = new ArrayList<Future<T>>();
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      // Its own, because one of the works can wait while it has the connection of the
      // administrator.
      try (var looking = administratorDatabase().getConnection();
          var connection = administratorDatabase().getConnection();
          var statement = connection.createStatement()) {
        connection.setAutoCommit(false);
        statement.execute(sql);
        for (var work : works) {
          running.add(callers.submit(work));
          waitUntilWaiting(looking, running.size());
        }
        then.run();
        if (keeps) {
          connection.commit();
        } else {
          connection.rollback();
        }
      }
    }
    return running;
  }

  private static void waitUntilWaiting(Connection looking, int count)
      throws InterruptedException, SQLException {
    var limit = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
    try (var question =
        looking.prepareStatement("SELECT count(*) = ? FROM pg_locks WHERE NOT granted")) {
      question.setInt(1, count);
      while (true) {
        try (var answer = question.executeQuery()) {
          if (answer.next() && answer.getBoolean(1)) {
            return;
          }
        }
        if (System.nanoTime() > limit) {
          throw new IllegalStateException("The work never waited for the lock");
        }
        Thread.sleep(10);
      }
    }
  }

  /**
   * The History as text: type, kind of actor and reason. In the order written, as the clock stands.
   */
  public List<String> history() {
    return asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details ->> 'REASON') FROM core.history
        ORDER BY happened_at, ctid\
        """);
  }

  /**
   * The same one for every statement, because signing in to the database takes longer than most.
   */
  private Connection administrator() throws SQLException {
    if (administrator == null) {
      administrator = administratorDatabase().getConnection();
    }
    return administrator;
  }

  /** Changes exactly one row. */
  synchronized void changeOne(String sql, Object... values) {
    try (var change = administrator().prepareStatement(sql)) {
      for (var index = 0; index < values.length; index++) {
        change.setObject(index + 1, values[index]);
      }
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("Nothing changed: " + sql);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  @PreDestroy
  synchronized void close() throws SQLException {
    if (administrator != null) {
      administrator.close();
    }
  }

  /** Each column of each table that holds the text. Both are found in the database itself. */
  public List<String> placesOf(String text) {
    return placesOf(text, "%s::text");
  }

  /** The same for a few digits, which an ID or a hash can have by chance. */
  public List<String> placesOfDigits(String digits) {
    return placesOf(digits, "regexp_replace(%s::text, '" + RandomParts.PATTERN + "', '-', 'g')");
  }

  private List<String> placesOf(String text, String read) {
    var places = new ArrayList<String>();
    for (var column :
        asAdministrator(
            """
            SELECT format('%I.%I %I', nspname, relname, attname) FROM pg_attribute a
              JOIN pg_class c ON c.oid = attrelid JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind IN ('r', 'p', 'm') AND attnum > 0 AND NOT attisdropped
              AND nspname !~ '^pg_' AND nspname <> 'information_schema' ORDER BY 1\
            """)) {
      var parts = column.split(" ");
      if (asAdministrator(
              "SELECT EXISTS (SELECT FROM %s WHERE strpos(lower(%s), lower('%s')) > 0)"
                  .formatted(parts[0], read.formatted(parts[1]), text))
          .equals(List.of("t"))) {
        places.add(parts[0] + "." + parts[1]);
      }
    }
    return places;
  }

  /**
   * When a Request got the status that it has, as a page that was loaded now shows it. Any moment
   * for one that isn't there.
   */
  public String sinceOf(Object request) {
    return asAdministrator(
            """
            SELECT to_char(coalesce(max(status_since), now()) AT TIME ZONE 'UTC',
              'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') FROM transfers.request WHERE id = '%s'\
            """
                .formatted(request))
        .getFirst();
  }

  /** Runs one statement with the role that sees every row, and gives the first column. */
  public synchronized List<String> asAdministrator(String sql) {
    var rows = new ArrayList<String>();
    try (var statement = administrator().createStatement()) {
      if (statement.execute(sql)) {
        try (var results = statement.getResultSet()) {
          while (results.next()) {
            rows.add(results.getString(1));
          }
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
    return rows;
  }
}
