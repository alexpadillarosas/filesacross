package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.COOKIE;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;

import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The calls that a browser makes for the passkeys of the Super Admin. */
@ApplicationScoped
public class PasskeyHelper {

  private static final String PATH = "/api/staff/passkeys";
  private static final String QUESTION = "__Host-passkey";
  private static final String LINK = "__Host-set-up";

  private final SignInHelper helper;
  private final TestClock clock;

  PasskeyHelper(SignInHelper helper, TestClock clock) {
    this.helper = helper;
    this.clock = clock;
  }

  /**
   * An account that only two passkeys let in.
   *
   * @param session opened with the second one
   */
  public record Complete(
      AuthenticatorApp app,
      PasskeyDevice first,
      String firstId,
      PasskeyDevice second,
      String secondId,
      String session) {}

  public Complete complete() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var first = new PasskeyDevice(false);
    var second = new PasskeyDevice(true);
    var firstId = added(session, "Laptop", first, app);
    session = SignInHelper.sessionIn(useFirst(session, firstId, first));
    var secondId = added(session, "Phone", second, app);
    session = SignInHelper.sessionIn(useFirst(session, secondId, second));
    return new Complete(app, first, firstId, second, secondId, session);
  }

  /** Before there are two passkeys in use. Gives its ID. */
  public String added(String session, String name, PasskeyDevice device, AuthenticatorApp app) {
    return idIn(add(session, name, device, typed(app)));
  }

  /** With a passkey in use. Gives its ID. */
  public String added(String session, String name, PasskeyDevice device, PasskeyDevice inUse) {
    return idIn(add(session, name, device, proof(session, null, inUse)));
  }

  public static String idIn(Response answer) {
    answer.then().statusCode(200);
    return answer.jsonPath().getString("id");
  }

  /** Both steps. Gives the first answer that isn't right, or the last one. */
  public Response add(String session, String name, PasskeyDevice device, Map<String, ?> proof) {
    var asked = start(session, name, proof);
    return asked.statusCode() == 200 ? keep(session, name, device.make(valuesIn(asked))) : asked;
  }

  public Response start(String session, String name, Map<String, ?> proof) {
    return send(session, PATH + "/new", Map.of("name", name, "proof", proof));
  }

  public Response keep(String session, String name, Map<String, String> made) {
    var body = new HashMap<String, Object>(made);
    body.put("name", name);
    return send(session, PATH, body);
  }

  /** The next code of the app, so that each one is used once. */
  public Map<String, String> typed(AuthenticatorApp app) {
    clock.forward(Duration.ofSeconds(30));
    return Map.of("password", PASSWORD, "code", app.codeAt(clock.instant()));
  }

  /**
   * @param removed the passkey to remove, or null to add one
   */
  public Map<String, ?> proof(String session, String removed, PasskeyDevice inUse) {
    var asked = askToConfirm(session, removed);
    asked.then().statusCode(200);
    return Map.of("use", inUse.use(valuesIn(asked)));
  }

  public Response askToConfirm(String session, String removed) {
    return send(
        session, PATH + "/confirmation", removed == null ? Map.of() : Map.of("passkey", removed));
  }

  public Response remove(String session, String passkey, Map<String, ?> proof) {
    return send(session, PATH + "/" + passkey + "/remove", proof);
  }

  /** As the page does it, which warns when one of two was used already. */
  public Response useFirst(String session, String passkey, PasskeyDevice device) {
    List<Map<String, ?>> all = list(session).jsonPath().getList("passkeys");
    var used = all.stream().filter(one -> one.get("lastUsedAt") != null).count();
    return useFirst(session, passkey, device, used == 1);
  }

  /**
   * @param endsOldWay whether the page has warned
   */
  public Response useFirst(
      String session, String passkey, PasskeyDevice device, boolean endsOldWay) {
    var asked = askForFirstUse(session, passkey);
    return asked.statusCode() == 200
        ? useFirst(session, passkey, device.use(valuesIn(asked)), endsOldWay)
        : asked;
  }

  public Response askForFirstUse(String session, String passkey) {
    return send(session, PATH + "/" + passkey + "/first-use/question", Map.of());
  }

  public Response useFirst(
      String session, String passkey, Map<String, String> answer, boolean endsOldWay) {
    var body = new HashMap<String, Object>(answer);
    body.put("endsOldWay", endsOldWay);
    return send(session, PATH + "/" + passkey + "/first-use", body);
  }

  public static Response list(String session) {
    return SignInHelper.getIn(session, PATH);
  }

  /** The question on the page for signing in, with the cookie that belongs to it. */
  public record Asked(Map<String, ?> question, String browser) {}

  public Response ask(String address) {
    return ask(address, "");
  }

  /**
   * @param browser what it got with an earlier question
   */
  public Response ask(String address, String browser) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", address)
        .header("Cookie", QUESTION + "=" + browser)
        .post("/api/staff/session/passkey/question");
  }

  public Asked ask() {
    return askedIn(ask(helper.otherAddress()));
  }

  public static Asked askedIn(Response answer) {
    answer.then().statusCode(200);
    return new Asked(valuesIn(answer), remember(answer.getCookie(QUESTION)));
  }

  public Response signIn(PasskeyDevice device) {
    var asked = ask();
    return signIn(asked.browser(), device.use(asked.question()));
  }

  public Response signIn(String browser, Map<String, String> answer) {
    return signInFrom(helper.otherAddress(), browser, answer);
  }

  /** In a browser that holds a session already. */
  public Response signInAfter(String session, Asked asked, PasskeyDevice device) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", helper.otherAddress())
        .header("Cookie", QUESTION + "=" + asked.browser() + "; " + COOKIE + "=" + session)
        .contentType("application/json")
        .body(device.use(asked.question()))
        .post("/api/staff/session/passkey");
  }

  public Response signInFrom(String address, String browser, Map<String, String> answer) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", address)
        .header("Cookie", QUESTION + "=" + browser)
        .contentType("application/json")
        .body(answer)
        .post("/api/staff/session/passkey");
  }

  /** Opens a link that sets up passkeys. Gives what only this browser holds. */
  public String open(String token) {
    var answer = SignInHelper.post("/api/staff/set-up/open", Map.of("token", token));
    answer.then().statusCode(200);
    if (answer.jsonPath().get("key") != null) {
      throw new AssertionError("This link is for a password");
    }
    return remember(answer.getCookie(LINK));
  }

  public Response addWith(String browser, String name, PasskeyDevice device) {
    var asked = sendWith(browser, "/new", Map.of("name", name));
    if (asked.statusCode() != 200) {
      return asked;
    }
    var body = new HashMap<String, Object>(device.make(valuesIn(asked)));
    body.put("name", name);
    return sendWith(browser, "", body);
  }

  /**
   * @param isLast whether the page has warned that this ends everything else
   */
  public Response useFirstWith(
      String browser, String passkey, PasskeyDevice device, boolean isLast) {
    var asked = askForFirstUseWith(browser, passkey);
    return asked.statusCode() == 200
        ? useFirstWith(browser, passkey, device.use(valuesIn(asked)), isLast, helper.otherAddress())
        : asked;
  }

  public Response askForFirstUseWith(String browser, String passkey) {
    return sendWith(browser, "/first-use/question", Map.of("passkey", passkey));
  }

  public Response useFirstWith(
      String browser, String passkey, Map<String, String> answer, boolean isLast, String address) {
    var body = new HashMap<String, Object>(answer);
    body.put("passkey", passkey);
    body.put("endsOldWay", isLast);
    return sendWith(address, browser, "/first-use", body);
  }

  public Response sendWith(String browser, String path, Map<String, ?> body) {
    return sendWith(helper.otherAddress(), browser, path, body);
  }

  private static Response sendWith(
      String address, String browser, String path, Map<String, ?> body) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", address)
        .header("Cookie", LINK + "=" + browser)
        .contentType("application/json")
        .body(body)
        .post("/api/staff/set-up/passkeys" + path);
  }

  /** From another address each time, so that no wrong try blocks another test. */
  private Response send(String session, String path, Map<String, ?> body) {
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", helper.otherAddress())
        .header("Cookie", COOKIE + "=" + session)
        .contentType("application/json")
        .body(body)
        .post(path);
  }

  public static Map<String, ?> valuesIn(Response answer) {
    return answer.jsonPath().getMap("$");
  }
}
