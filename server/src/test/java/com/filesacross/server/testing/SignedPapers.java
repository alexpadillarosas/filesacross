package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import jakarta.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * Staff who print a form, attach its scan and confirm it, all of it through the server and with no
 * invented row in between. So whoever needs a Request that was signed on paper gets a real one.
 */
@Singleton
public class SignedPapers {

  /** Nobody looks into it here: {@link TestChecks} says what it is. */
  public static final byte[] SCAN = "An invented scan".getBytes(StandardCharsets.UTF_8);

  public static final String SIGNER = remember("Pia Papersigner");
  public static final String SIGNER_EMAIL = remember("pia@papersigner.example");

  private static final DateTimeFormatter TYPED = DateTimeFormatter.ofPattern("d/M/yyyy");

  /** One person who is signed in, and one Request. */
  public record Desk(UUID practice, String request, String session, Person person) {

    public Response see() {
      return SignInHelper.getIn(session, path(""));
    }

    /** From a page of this person. */
    public Response press(String what) {
      return post(what, Map.of());
    }

    public Response post(String what, Map<String, ?> body) {
      var all = new HashMap<String, Object>(Map.of("pressedBy", person.email()));
      all.putAll(body);
      return postIn(session, path(what), all);
    }

    private String path(String what) {
      return "/api/staff/practices/%s/requests/%s/paper-form%s".formatted(practice, request, what);
    }
  }

  private final SignInHelper helper;
  private final TwoPractices practices;
  private final TestClock clock;
  private final TestUploads store;
  private final TestPapers papers;
  private final TestScans scanner;
  private final TestChecks checks;
  private final ScanWork scans;
  private final CheckWork work;

  SignedPapers(
      SignInHelper helper,
      TwoPractices practices,
      TestClock clock,
      TestUploads store,
      TestPapers papers,
      TestScans scanner,
      TestChecks checks,
      ScanWork scans,
      CheckWork work) {
    this.helper = helper;
    this.practices = practices;
    this.clock = clock;
    this.store = store;
    this.papers = papers;
    this.scanner = scanner;
    this.checks = checks;
    this.scans = scans;
    this.work = work;
  }

  public void clear() {
    papers.clear();
    store.clear();
    scanner.clear();
    checks.clear();
  }

  /** Somebody who is signed in now. */
  public Desk desk(Practice practice, Object request, Person person) {
    return new Desk(practice.id(), request.toString(), practices.sessionOf(person), person);
  }

  public static int print(Desk by) {
    var printed = by.press("/print");
    printed.then().statusCode(200);
    return printed.jsonPath().getInt("version");
  }

  public static Map<String, Object> file(String name, int size) {
    return new HashMap<>(
        Map.of("press", UUID.randomUUID(), "name", name, "size", size, "modified", 1));
  }

  /** The whole way of a scan into the store. */
  public String attach(Desk by, byte[] content) {
    var added = by.post("/files/add", file("scan.pdf", content.length));
    added.then().statusCode(200);
    var file = added.jsonPath().getString("file");
    send(by, file, content);
    by.press("/files/" + file + "/finish").then().statusCode(204);
    return file;
  }

  /** All of it but the last press. */
  public void send(Desk by, String file, byte[] content) {
    var signed =
        by.post(
            "/files/" + file + "/part",
            Map.of("number", 1, "checksum", HexFormat.of().formatHex(sha256(content))));
    signed.then().statusCode(200);
    assertThat(store.put(signed.jsonPath().getString("address"), content)).isTrue();
    papers.arrive(storedName(file), content);
  }

  private UUID storedName(String file) {
    return UUID.fromString(one("SELECT stored_name FROM core.incoming_file WHERE id = '%s'", file));
  }

  private String one(String sql, Object... values) {
    return helper.asAdministrator(sql.formatted(values)).getFirst();
  }

  /** The scanner says this about a scan that has arrived. */
  public void say(String file, String result) {
    scanner.say(
        storedName(file),
        one("SELECT etag FROM core.incoming_file WHERE id = '%s'", file),
        "COMPLETED",
        result);
  }

  /** It comes through every check. */
  public void pass(String file) {
    say(file, "NO_THREATS_FOUND");
    scans.runDue();
    work.runDue();
    assertThat(one("SELECT state FROM core.incoming_file WHERE id = '%s'", file))
        .isEqualTo("CLEARED");
  }

  /** A scan that this person can confirm. */
  public String ready(Desk by) {
    return ready(by, SCAN);
  }

  public String ready(Desk by, byte[] content) {
    var file = attach(by, content);
    pass(file);
    by.press("/look").then().statusCode(200);
    return file;
  }

  /** Everything is right, and the Patient signed today. */
  public Map<String, Object> typed(String file, int version) {
    return new HashMap<>(
        Map.of(
            "file",
            file,
            "version",
            version,
            "signedOn",
            today(),
            "readable",
            true,
            "signed",
            true,
            "rightForm",
            true));
  }

  private String today() {
    return LocalDate.ofInstant(clock.instant(), ZoneId.of("Australia/Sydney")).format(TYPED);
  }

  /** Somebody who signs for the Patient, as Staff type it from the paper. */
  public static Map<String, Object> signer() {
    return new HashMap<>(Map.of("name", SIGNER, "email", SIGNER_EMAIL, "authority", "PARENT"));
  }

  /** The Patient signed, and somebody else when the form was prepared for that. */
  public void sign(Desk by) {
    var version = print(by);
    var typed = typed(ready(by), version);
    if (one(
            """
            SELECT someone_else_signs FROM transfers.signing_pack p
              JOIN transfers.request r ON r.pack_id = p.id WHERE r.id = '%s'\
            """,
            by.request())
        .equals("t")) {
      typed.put("signer", signer());
    }
    by.post("/confirm", typed).then().statusCode(204);
  }
}
