package com.filesacross.server.testing;

import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ScanWork;
import com.filesacross.server.testing.OpenedRequests.Opened;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Somebody at an Old Practice who adds files and sends them, and what the checks say about them.
 */
@Singleton
public class TestSender {

  public static final String NAME = "Rita Receptionist";

  private static final byte[] CONTENT = "An invented record".getBytes(StandardCharsets.UTF_8);

  private final SignInHelper helper;
  private final TestClock clock;
  private final TestUploads store;
  private final TestScans scanner;
  private final TestChecks checks;
  private final ScanWork scans;
  private final CheckWork work;

  TestSender(
      SignInHelper helper,
      TestClock clock,
      TestUploads store,
      TestScans scanner,
      TestChecks checks,
      ScanWork scans,
      CheckWork work) {
    this.helper = helper;
    this.clock = clock;
    this.store = store;
    this.scanner = scanner;
    this.checks = checks;
    this.scans = scans;
    this.work = work;
  }

  public void clear() {
    store.clear();
    scanner.clear();
    checks.clear();
  }

  /** The whole way of a file into the store. */
  public String upload(Opened by, String name) {
    return upload(by, name, null);
  }

  public String upload(Opened by, String name, String replaces) {
    // The clock can stand still, and the files are shown in the order of their time.
    clock.forward(Duration.ofMillis(1));
    var body = new HashMap<String, Object>();
    body.put("press", UUID.randomUUID());
    body.put("name", name);
    body.put("size", CONTENT.length);
    body.put("modified", 1);
    if (replaces != null) {
      body.put("replaces", replaces);
    }
    var added = by.post("/files/add", body);
    added.then().statusCode(200);
    var file = added.jsonPath().getString("file");
    var signed =
        by.post(
            "/files/" + file + "/part",
            Map.of("number", 1, "checksum", HexFormat.of().formatHex(sha256(CONTENT))));
    assertThat(store.put(signed.jsonPath().getString("address"), CONTENT)).isTrue();
    by.post("/files/" + file + "/finish", null).then().statusCode(204);
    return file;
  }

  /** The scanner finds no virus. Our own check still has to look. */
  public void scan(String file) {
    say(file, "NO_THREATS_FOUND");
    scans.runDue();
  }

  public void say(String file, String result) {
    var stored =
        helper
            .asAdministrator(
                "SELECT stored_name || ' ' || etag FROM core.incoming_file WHERE id = '%s'"
                    .formatted(file))
            .getFirst()
            .split(" ");
    scanner.say(UUID.fromString(stored[0]), stored[1], "COMPLETED", result);
  }

  public void check(String file, Answer answer) {
    scan(file);
    checks.answer(answer);
    work.runDue();
    checks.clear();
  }

  public void check(String file, Compared compared) {
    check(file, new Answer.Passed(compared));
  }

  public static JsonPath files(Opened by) {
    var answer = by.post("/files", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** From a page that shows how it is now. */
  public static Response send(Opened by, String... files) {
    return send(by, UUID.randomUUID(), List.of(files), confirmed(by), NAME);
  }

  /** What the page shows as confirmed. */
  public static List<String> confirmed(Opened by) {
    return files(by).getList("files.findAll { it.state == 'CONFIRMED' }.id");
  }

  /**
   * @param confirmed those that the page shows as confirmed
   */
  public static Response send(
      Opened by, UUID press, List<String> files, List<String> confirmed, String name) {
    return by.post(
        "/send",
        Map.of(
            "press",
            press,
            "files",
            files,
            "confirmedFiles",
            confirmed,
            "name",
            name,
            "kind",
            "FULL"));
  }

  /** The first one is accepted. The other one isn't, and is left out. */
  public void sendWithout(Opened by, String file, String missing) {
    send(by, file, missing).then().statusCode(200);
    check(file, Compared.MATCHED);
    check(missing, new Answer.Refused(RefusedWhy.PASSWORD, null));
    leaveOut(by, missing).then().statusCode(200);
  }

  /** What was missing is sent. The page doesn't ask for a kind again. */
  public static Response sendMissing(Opened by, String file) {
    return by.post(
        "/send",
        Map.of(
            "press",
            UUID.randomUUID(),
            "files",
            List.of(file),
            "confirmedFiles",
            confirmed(by),
            "name",
            NAME));
  }

  public static Response leaveOut(Opened by, String file) {
    return by.post("/files/" + file + "/leave-out", null);
  }
}
