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
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.postgresql.ds.PGSimpleDataSource;

/** One invented Super Admin, and the calls that a browser makes. */
@ApplicationScoped
public class SignInHelper {

  public static final String EMAIL = remember("robin.invented@clinic.example");
  public static final String PASSWORD = remember("invented horse battery");
  public static final String WRONG_PASSWORD = remember("invented wrong password");
  public static final String COOKIE = "__Host-session";

  /** The start of a time step of authenticator codes. */
  public static final Instant START = Instant.parse("2026-12-24T01:00:00Z");

  private final AtomicInteger addresses = new AtomicInteger();

  @ConfigProperty(name = "filesacross.db.url")
  String url;

  private final TestClock clock;

  SignInHelper(TestClock clock) {
    this.clock = clock;
  }

  /** An empty system at a fixed time. */
  public void startEmpty() {
    asOwner("TRUNCATE core.person, core.set_up_link, core.session, core.sign_in_try, core.setting");
    asOwner("TRUNCATE core.history");
    clock.stopAt(START);
  }

  public PGSimpleDataSource ownerDatabase() {
    var database = new PGSimpleDataSource();
    database.setUrl(url);
    database.setUser(TestDatabase.MIGRATOR);
    database.setPassword(TestDatabase.MIGRATOR_PASSWORD);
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

  /** Finishes the set-up with the code of now, which is used up then. */
  public AuthenticatorApp finishSetUp(String token) {
    var app = open(token);
    finish(token, PASSWORD, app.codeAt(clock.instant())).then().statusCode(204);
    return app;
  }

  /** A finished account, at a moment when a new code can be used. */
  public AuthenticatorApp account() {
    var app = finishSetUp(newLink());
    clock.forward(java.time.Duration.ofSeconds(30));
    return app;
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
    var body = new HashMap<String, String>();
    body.put("email", email);
    body.put("password", password);
    body.put("code", code);
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", address)
        .contentType("application/json")
        .body(body)
        .post("/api/staff/session");
  }

  /** The token of a new session. */
  public String signedIn(AuthenticatorApp app) {
    var answer = signIn(EMAIL, PASSWORD, app.codeAt(clock.instant()));
    answer.then().statusCode(204);
    return remember(answer.getCookie(COOKIE));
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
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .contentType("application/json")
        .body(body)
        .post(path);
  }

  /**
   * Starts each work while another transaction holds what the statement locks, the next one only
   * when the one before waits. Then lets go, and gives the results in the same order.
   */
  @SafeVarargs
  public final <T> List<Future<T>> whileLocked(String sql, Callable<T>... works) throws Exception {
    var running = new ArrayList<Future<T>>();
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      try (var connection = ownerDatabase().getConnection();
          var statement = connection.createStatement()) {
        connection.setAutoCommit(false);
        statement.execute(sql);
        for (var work : works) {
          running.add(callers.submit(work));
          waitUntilWaiting(running.size());
        }
        connection.rollback();
      }
    }
    return running;
  }

  private void waitUntilWaiting(int count) throws InterruptedException {
    var limit = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
    while (!asOwner("SELECT count(*) FROM pg_locks WHERE NOT granted")
        .equals(List.of("" + count))) {
      if (System.nanoTime() > limit) {
        throw new IllegalStateException("The work never waited for the lock");
      }
      Thread.sleep(10);
    }
  }

  /**
   * The History as text: type, kind of actor and reason. In the order written, as the clock stands.
   */
  public List<String> history() {
    return asOwner(
        """
        SELECT concat_ws(' ', type, actor_kind, details ->> 'REASON') FROM core.history
        ORDER BY happened_at, ctid\
        """);
  }

  /** Runs one statement with the role that owns the tables, and gives the first column. */
  public List<String> asOwner(String sql) {
    var rows = new ArrayList<String>();
    try (var connection =
            DriverManager.getConnection(
                url, TestDatabase.MIGRATOR, TestDatabase.MIGRATOR_PASSWORD);
        var statement = connection.createStatement()) {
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
