package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;

import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.Sendings;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Requests that a visitor signed, that Staff sent, and that an Old Practice opened with its code,
 * all of it through the server and with no invented row in between.
 */
@ApplicationScoped
public class OpenedRequests {

  public static final String PATIENT = remember("Zoë <Invented> & Söhne");
  public static final String PREVIOUS_NAME = remember("Zoë Nguyễn");
  public static final String EMAIL = remember("zoe@patient.example");
  public static final String SIGNER = remember("Sam Signer");
  public static final String SIGNER_EMAIL = remember("sam@signer.example");
  public static final String HELPER = remember("Hal Helper");

  private static final List<List<Integer>> LINE =
      List.of(List.of(100, 200, 400, 100, 700, 300), List.of(800, 50));

  /** Who signs, and how. */
  public enum How {
    DRAWN,
    TYPED,
    HELPED,
    PARENT,
    OTHER
  }

  /**
   * An Old Practice that is asked.
   *
   * @param reference of its Request, as if by chance
   */
  public record Asked(UUID entry, String name, String suburb, String phone, String reference) {}

  /**
   * One Request that is open in one browser.
   *
   * @param token of the link
   * @param link its ID
   * @param cookies of the browser
   */
  public record Opened(
      Asked asked, String request, String token, String link, Map<String, String> cookies) {

    public Response post(String what, Object body) {
      return call("POST", what, body);
    }

    public Response call(String method, String what, Object body) {
      var request =
          Sites.on(VISITOR_HOST)
              .header("Origin", VISITOR_ORIGIN)
              .cookies(cookies)
              .contentType("application/json");
      if (body != null) {
        request.body(body);
      }
      return request.request(method, "/api/visitor/links/" + link + what);
    }

    /** What the link of the email says. */
    public Response reopen() {
      return Sites.on(VISITOR_HOST)
          .header("Origin", VISITOR_ORIGIN)
          .cookies(cookies)
          .contentType("application/json")
          .body(Map.of("token", token, "reopen", true))
          .post("/api/visitor/links/open");
    }
  }

  private final SignInHelper helper;
  private final TwoPractices practices;
  private final TestClock clock;
  private final Sendings sendings;
  private final PersonEmails people;

  OpenedRequests(
      SignInHelper helper,
      TwoPractices practices,
      Clock clock,
      Sendings sendings,
      PersonEmails people) {
    this.helper = helper;
    this.practices = practices;
    this.clock = (TestClock) clock;
    this.sendings = sendings;
    this.people = people;
  }

  /**
   * @param practice of {@link TwoPractices#add}, with nothing signed
   * @param how who signs
   * @param asked all that this one signature is for. Another practice can have asked them before
   * @return each one, open in a browser of its own, in the same order
   */
  public List<Opened> open(Practice practice, How how, List<Asked> asked) {
    return open(practice, how, asked, () -> {});
  }

  /**
   * @param beforeSigning what Staff do while the form waits for its signature
   */
  public List<Opened> open(Practice practice, How how, List<Asked> asked, Runnable beforeSigning) {
    prepare(practice, how, asked);
    beforeSigning.run();
    sign(practice, how);
    var requests = new ArrayList<Opened>();
    for (var one : asked) {
      requests.add(send(practice, one));
    }
    return requests;
  }

  private void prepare(Practice practice, How how, List<Asked> asked) {
    practices.checkCompletely(practice, "0255501199");
    helper.asAdministrator(
        "UPDATE core.practice SET software = 'Invented Records 7' WHERE id = '%s'"
            .formatted(practice.id()));
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s', previous_name = '%s',
          patient_email = '%s', patient_phone = '0491570006', appointment_date = '2027-02-03',
          someone_else_signs = %s WHERE id = '%s'\
        """
            .formatted(
                PATIENT,
                PREVIOUS_NAME,
                EMAIL,
                how == How.PARENT || how == How.OTHER,
                practice.signingPack()));
    for (var one : asked) {
      helper.asAdministrator(
          """
          INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
            needs_approval)
          VALUES ('%s', '%s', '%s', 'NSW', '%s', 'https://listing.example/%s', false)
          ON CONFLICT DO NOTHING;
          INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
            created_at, practice_id)
          SELECT gen_random_uuid(), pack_id, '%s', '%s', status, status_since, created_at,
            practice_id FROM transfers.request WHERE id = '%s'\
          """
              .formatted(
                  one.entry(),
                  one.name(),
                  one.suburb(),
                  one.phone(),
                  one.entry(),
                  one.entry(),
                  one.reference(),
                  practice.request()));
    }
    helper.asAdministrator(
        "DELETE FROM transfers.request_opening WHERE request_id = '%s'"
            .formatted(practice.request()));
    helper.asAdministrator(
        "DELETE FROM transfers.request WHERE id = '%s'".formatted(practice.request()));
  }

  /**
   * Signs the pack of this practice at the tablet.
   *
   * @param practice also one of {@link Practice#withPack}
   */
  public void sign(Practice practice, How how) {
    var cookie = SignInHelper.VISITOR + "=" + practices.openForm(practice);
    var signature = new HashMap<String, Object>();
    switch (how) {
      case DRAWN, TYPED -> {}
      case HELPED -> signature.put("helper", HELPER);
      case PARENT, OTHER -> {
        var signer = new HashMap<String, Object>();
        signer.put("name", SIGNER);
        signer.put("email", SIGNER_EMAIL);
        signer.put("phone", "0491 570 156");
        signer.put("authority", how.name());
        signer.put("words", how == How.OTHER ? "Executor & <friend>" : null);
        signature.put("signer", signer);
      }
    }
    // Only a form with somebody else in it is asked for again.
    var says =
        signature.isEmpty()
            ? form(cookie).get("/api/visitor/forms/" + practice.openForm())
            : visit(practice, cookie, "/who", signature);
    says.then().statusCode(200);
    signature.put("fingerprint", says.jsonPath().getString("says.fingerprint"));
    signature.put("confirmed", true);
    if (how == How.TYPED || how == How.HELPED) {
      signature.putAll(Map.of("method", "TYPED", "typedName", PATIENT, "ticked", true));
    } else {
      signature.putAll(Map.of("method", "DRAWN", "strokes", LINE));
    }
    visit(practice, cookie, "/sign", signature).then().statusCode(204);
    if (how == How.PARENT || how == How.OTHER) {
      helper.changeOne(
          """
          INSERT INTO transfers.signer_check (pack_id, seen, checked_by, checked_at, practice_id)
          VALUES (?, 'An invented licence', ?, now(), ?)\
          """,
          practice.signingPack(),
          practice.practiceAdmin(),
          practice.id());
    }
  }

  private static Response visit(Practice practice, String cookie, String what, Object body) {
    return form(cookie).body(body).post("/api/visitor/forms/" + practice.openForm() + what);
  }

  private static RequestSpecification form(String cookie) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("Cookie", cookie)
        .contentType("application/json");
  }

  private Opened send(Practice practice, Asked asked) {
    var staff = practices.person(practice, "STAFF");
    var address =
        helper
            .asAdministrator(
                "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(asked.entry()))
            .stream()
            .findFirst()
            .orElseGet(() -> practices.confirmAddress(practice, asked.entry()));
    var request =
        helper
            .asAdministrator(
                "SELECT id FROM transfers.request WHERE entry_id = '%s' AND practice_id = '%s'"
                    .formatted(asked.entry(), practice.id()))
            .getFirst();
    postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/send".formatted(practice.id(), request),
            Map.of("pressedBy", staff.email(), "address", address, "urgent", true, "version", 0))
        .then()
        .statusCode(204);
    return openSent(asked, request);
  }

  /** The seconds to undo it pass, and the Old Practice opens it with the code of its email. */
  public Opened openSent(Asked asked, String request) {
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    var token = remember(SentEmails.tokenIn(newEmail()));
    var link =
        helper
            .asAdministrator(
                """
                SELECT id FROM core.access_grant WHERE purpose = 'UPLOAD' AND subject_id = '%s'\
                """
                    .formatted(request))
            .getFirst();
    var opened = new Opened(asked, request, token, link, new LinkedHashMap<>());
    enter(opened);
    return opened;
  }

  /**
   * Staff press "Send again".
   *
   * @param address the one that they see, which has to be another one than before
   */
  public Response pressSendAgain(Practice practice, Opened before, String address) {
    var staff = practices.person(practice, "STAFF");
    var version =
        helper
            .asAdministrator(
                "SELECT sending_version FROM transfers.request WHERE id = '%s'"
                    .formatted(before.request()))
            .getFirst();
    return postIn(
        practices.sessionOf(staff),
        "/api/staff/practices/%s/requests/%s/send-again".formatted(practice.id(), before.request()),
        Map.of(
            "pressedBy",
            staff.email(),
            "address",
            address,
            "urgent",
            false,
            "version",
            Integer.parseInt(version)));
  }

  /** The same, and it leaves and is opened with the new link, in a browser of its own. */
  public Opened sendAgain(Practice practice, Opened before, String address) {
    pressSendAgain(practice, before, address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    return openNewest(before);
  }

  /** The link that works now, whose email waits alone, in a browser of its own. */
  public Opened openNewest(Opened before) {
    return openFrom(before, newEmail());
  }

  /** The same from an email that has left already. */
  public Opened openFrom(Opened before, Email email) {
    var token = remember(SentEmails.tokenIn(email));
    var link =
        helper
            .asAdministrator(
                """
                SELECT id FROM core.access_grant WHERE purpose = 'UPLOAD' AND subject_id = '%s'
                  AND ended_at IS NULL\
                """
                    .formatted(before.request()))
            .getFirst();
    var opened = new Opened(before.asked(), before.request(), token, link, new LinkedHashMap<>());
    enter(opened);
    return opened;
  }

  /** The only email that waits. The Patient hears at the same time that it was sent. */
  private Email newEmail() {
    SentEmails.clear();
    people.sendOthers();
    return SentEmails.all().getLast();
  }

  /** With the code that its email shows, which is the only one that waits. */
  public void enter(Opened opened) {
    opened.post("/code", Map.of("token", opened.token(), "codesSent", 0)).then().statusCode(200);
    var body = new HashMap<String, Object>();
    body.put("token", opened.token());
    body.put("code", SentEmails.codeIn(newEmail()));
    body.put("remember", true);
    // The first answer only gives a new browser the cookie that tells it from others.
    for (var status : opened.cookies().isEmpty() ? List.of(422, 200) : List.of(200)) {
      var answer = opened.post("/enter", body);
      answer.then().statusCode(status);
      answer.getCookies().forEach((name, value) -> opened.cookies().put(name, remember(value)));
    }
  }
}
