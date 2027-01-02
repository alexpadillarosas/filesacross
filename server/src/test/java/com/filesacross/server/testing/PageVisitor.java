package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A browser on the public page of a practice, with one form. Everything in it is invented.
 *
 * @param cookie of the page that is open
 * @param network from which it asks
 * @param form everything that somebody typed, as the page sends it
 */
public record PageVisitor(
    Practice practice, String cookie, String network, Map<String, Object> form) {

  public static final String ADDRESS = remember("zoe@patient.example");
  public static final String NAME = remember("Zo\u00eb Quillfeather");

  /** Somebody who signs for themselves, and types an Old Practice that isn't in the list. */
  public static PageVisitor of(Practice practice, TwoPractices practices, SignInHelper helper) {
    var form = new HashMap<String, Object>();
    form.put("form", UUID.randomUUID().toString());
    form.put("name", NAME);
    form.put("dateOfBirth", "23/4/1961");
    form.put("email", ADDRESS);
    form.put("oldPractices", List.of(typed("Typed Rooms", "Parkes")));
    return new PageVisitor(practice, practices.openPage(practice), helper.otherAddress(), form);
  }

  public static Map<String, Object> typed(String name, String suburb) {
    return Map.of("name", name, "suburb", suburb);
  }

  public static Map<String, Object> listed(String name, String suburb) {
    return Map.of("name", name, "suburb", suburb, "state", "NSW");
  }

  /** The same browser, with another value there. */
  public PageVisitor with(String field, Object value) {
    var changed = new HashMap<>(form);
    changed.put(field, value);
    return new PageVisitor(practice, cookie, network, changed);
  }

  /** The same form in another browser. */
  public PageVisitor in(String otherCookie) {
    return new PageVisitor(practice, otherCookie, network, form);
  }

  public PageVisitor from(String otherNetwork) {
    return new PageVisitor(practice, cookie, otherNetwork, form);
  }

  public String id() {
    return form.get("form").toString();
  }

  /** Whoever signs. */
  public String address() {
    return form.get("signer") instanceof Map<?, ?> signer
        ? signer.get("email").toString()
        : form.get("email").toString();
  }

  public Response send(String what, Object body) {
    return post(practice.publicPage() + "/" + what, body);
  }

  /** To another page, or to none. */
  public Response post(String path, Object body) {
    var request =
        on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("X-Forwarded-For", network)
            .contentType("application/json")
            .body(body);
    return (cookie == null ? request : request.header("Cookie", cookie))
        .post("/api/visitor/public-pages/" + path);
  }

  public Response check() {
    return send("form", form);
  }

  public Response ask() {
    return send("codes", Map.of("form", id(), "email", address()));
  }

  public Response enter(String code) {
    return send("codes/enter", Map.of("form", id(), "email", address(), "code", code));
  }

  /** Asks for a code, and reads it in the newest email to this address. */
  public String code(EmailWorker emails) {
    var before = codes();
    ask().then().statusCode(200);
    emails.sendDue();
    var now = new ArrayList<>(codes());
    before.forEach(now::remove);
    if (now.size() != 1) {
      throw new AssertionError("There isn't one new code but " + now.size());
    }
    return now.getFirst();
  }

  private List<String> codes() {
    return SentEmails.all().stream()
        .filter(email -> email.to().equals(address()))
        .filter(email -> email.text().contains("Your code is"))
        .map(SentEmails::codeIn)
        .toList();
  }

  /** With the right code. */
  public void confirm(EmailWorker emails) {
    enter(code(emails)).then().statusCode(204);
  }

  /** What the form says now. */
  public String fingerprint() {
    var answer = check();
    answer.then().statusCode(200);
    return answer.jsonPath().getString("fingerprint");
  }

  /** With a typed name. */
  public Map<String, Object> signature(String fingerprint) {
    var name =
        form.get("signer") instanceof Map<?, ?> signer ? signer.get("name") : form.get("name");
    var body = new HashMap<String, Object>();
    body.put("details", form);
    body.put("fingerprint", fingerprint);
    body.put("confirmed", true);
    body.put("method", "TYPED");
    body.put("typedName", name);
    body.put("ticked", true);
    return body;
  }

  public Response sign(String fingerprint) {
    return send("signature", signature(fingerprint));
  }

  /** As the page does it: reads the form, and signs exactly that. */
  public Response sign() {
    return sign(fingerprint());
  }
}
