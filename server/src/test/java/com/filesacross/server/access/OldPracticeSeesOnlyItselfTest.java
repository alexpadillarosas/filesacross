package com.filesacross.server.access;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.AnswerKind;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * One signature can be for several Old Practices, and none of them may learn that there are others
 * (FR-9). So whoever is asked alone and whoever is asked with others get the same bytes from every
 * call with their link, when everything else is the same.
 */
@ServerTest
class OldPracticeSeesOnlyItselfTest {

  private static final Asked OWN =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  /** The form has them in the order of their names. */
  private static final List<Asked> BEFORE =
      List.of(
          other("ab", "Aardvark Rooms", "Parkes", "0255502020", "CCC-CCD"),
          other("ac", "Banksia Doctors", "Orange", "0255503030", "DDD-DDF"));

  private static final List<Asked> AFTER =
      List.of(
          other("ad", "Wattle Medical", "Bathurst", "0255504040", "FFF-FFG"),
          other("ae", "Zebra Surgery", "Lithgow", "0255505050", "GGG-GGH"));

  private static Asked other(
      String end, String name, String suburb, String phone, String reference) {
    return new Asked(
        UUID.fromString("0197e000-0000-7000-8000-0000000000" + end),
        remember(name),
        suburb,
        phone,
        reference);
  }

  /** What the others answer before, each with words that nobody else may see. */
  private static final List<AnswerKind> ANSWERS =
      List.of(AnswerKind.PHONE_FIRST, AnswerKind.CANNOT_SEND);

  private static final String REASON = remember("Invented words of another clinic");

  /** Files that the clinics chose. */
  private static final String OWN_FILE = "invented-own-export.pdf";

  private static final String OTHER_FILE = remember("invented-export-of-another-clinic.pdf");

  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject TestClock clock;
  @Inject TestUploads store;

  @AfterEach
  void runNormally() {
    store.clear();
    clock.runNormally();
  }

  /**
   * Everything that a browser can get with one link.
   *
   * @param answers each with its status and headers
   */
  private record Seen(List<String> answers, byte[] pdf) {}

  @ParameterizedTest
  @EnumSource(How.class)
  void whoeverIsAskedWithOthersGetsWhatOneAloneWouldGet(How how) throws IOException {
    var alone = seenBy(how, List.of(OWN));
    assertThat(alone.answers()).anyMatch(answer -> answer.contains("Middle Street Clinic"));
    for (var others :
        List.of(
            List.of(OWN, AFTER.get(0), AFTER.get(1)),
            List.of(BEFORE.get(0), OWN, AFTER.get(0)),
            List.of(BEFORE.get(0), BEFORE.get(1), OWN))) {
      var together = seenBy(how, others);
      assertThat(together.answers()).isEqualTo(alone.answers());
      assertThat(together.pdf()).isEqualTo(alone.pdf());
    }
  }

  private Seen seenBy(How how, List<Asked> asked) throws IOException {
    helper.startEmpty();
    var practice = practices.add().one();
    practices.nothingIsSigned();
    // It comes last, so the same time passed since it was opened. The form has its own order.
    var inOrder = new ArrayList<>(asked);
    inOrder.remove(OWN);
    inOrder.add(OWN);
    var all = requests.open(practice, how, inOrder);
    var own = all.stream().filter(one -> one.asked().equals(OWN)).findFirst().orElseThrow();
    var file = began(own, OWN_FILE);
    for (var one : all) {
      if (one != own) {
        began(one, OTHER_FILE);
        var kind = ANSWERS.get(all.indexOf(one));
        one.post("/answer", Map.of("kind", kind, "reason", REASON, "press", UUID.randomUUID()))
            .then()
            .statusCode(200);
      }
    }
    remindTheOthers(own);
    var press = UUID.randomUUID();
    var pdf = new byte[1][];
    var answers = new ArrayList<String>();
    for (var entry : callsWithALink()) {
      var what = entry.path().substring("/api/visitor/links/{link}".length());
      var path = what.replace("{file}", file);
      var answer = own.call(entry.method(), path, body(own, entry, press));
      if (answer.contentType().equals("application/pdf")) {
        assertThat(answer.statusCode()).isEqualTo(200);
        pdf[0] = answer.asByteArray();
      }
      answers.add(
          entry.method() + " " + what + "\n" + withoutSecrets(answer, own).replace(file, "FILE"));
    }
    // The same for whatever takes the link itself.
    answers.add(withoutSecrets(opened(own), own));
    assertThat(pdf[0]).isNotNull();
    // Both were really asked, and not only refused for what the call had in it.
    assertThat(answers)
        .anyMatch(answer -> answer.startsWith("POST /answer\n200\n"))
        .anyMatch(answer -> answer.startsWith("POST /reminder\n200\n"))
        .anyMatch(answer -> answer.contains("{\"answered\":true}"));
    assertThat(answers).anyMatch(answer -> answer.contains(OWN_FILE));
    var everything = String.join("\n", answers) + everythingIn(pdf[0]);
    assertThat(everything).contains("Middle Street Clinic", OpenedRequests.PATIENT);
    assertThat(everything)
        .doesNotContain(REASON, OTHER_FILE)
        .doesNotContain(practice.signingPack().toString(), OWN.entry().toString(), own.request())
        // The appointment. Its year alone could be a part of any number in the PDF.
        .doesNotContain("3 February", "February 2027", "2027-02-03")
        // The days of the others.
        .doesNotContain("2027-01-19", "2027-01-20");
    for (var one : all) {
      if (one != own) {
        assertThat(everything)
            .doesNotContainIgnoringCase(
                one.asked().name(),
                one.asked().suburb(),
                one.asked().phone(),
                asPeopleWrite(one.asked().phone()),
                one.asked().reference(),
                one.asked().entry().toString(),
                one.request(),
                one.link());
      }
    }
    return new Seen(answers, pdf[0]);
  }

  /** Each other one got a reminder, ran out of them, is paused and asked for one. */
  private void remindTheOthers(Opened own) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_reminder (id, request_id, grant_id, number, was_opened, made_at,
          made_on, practice_id)
        SELECT gen_random_uuid(), request_id, grant_id, 1, true, sent_at, sent_at::date, practice_id
          FROM transfers.request_sending WHERE request_id <> '%1$s';
        UPDATE transfers.request SET reminders_ran_out_at = now() WHERE id <> '%1$s';
        UPDATE transfers.request SET paused_until = '2027-01-20', pause_reason = '%2$s',
          remind_on = '2027-01-19' WHERE id <> '%1$s'\
        """
            .formatted(own.request(), REASON));
  }

  /** Before anybody answers, because a Request that was refused takes no files. */
  private static String began(Opened by, String name) {
    var answer =
        by.post(
            "/files/add",
            Map.of("press", UUID.randomUUID(), "name", name, "size", 3, "modified", 0));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("file");
  }

  /** With the space, because a few digits alone can be anywhere in the bytes of a PDF by chance. */
  private static String asPeopleWrite(String phone) {
    return phone.substring(2, 6) + " " + phone.substring(6);
  }

  /** A later endpoint joins by itself. What closes the Request comes at the end. */
  private static List<EndpointRegistry.Entry> callsWithALink() {
    var calls =
        EndpointRegistry.ENTRIES.stream()
            .filter(entry -> entry.path().contains("{link}"))
            .sorted(Comparator.comparing(entry -> entry.path().endsWith("/leave")))
            .toList();
    assertThat(calls).hasSizeGreaterThan(7);
    return calls;
  }

  private static Map<String, Object> body(Opened own, EndpointRegistry.Entry entry, UUID press) {
    return entry.method().equals("GET")
        ? null
        : Map.of(
            "token",
            own.token(),
            "reopen",
            true,
            "codesSent",
            1,
            "code",
            "000000",
            "remember",
            false,
            "kind",
            AnswerKind.NEEDS_HELP,
            "press",
            press,
            "day",
            "8/1/2027");
  }

  private static Response opened(Opened own) {
    return Sites.on(Sites.VISITOR_HOST)
        .header("Origin", Sites.VISITOR_ORIGIN)
        .cookies(own.cookies())
        .contentType("application/json")
        .body(Map.of("token", own.token(), "reopen", true))
        .post("/api/visitor/links/open");
  }

  /**
   * With all headers. Only what is made for each visit, by chance or from its time, is left out.
   */
  private static String withoutSecrets(Response answer, Opened own) {
    var headers =
        answer.headers().asList().stream()
            .filter(header -> !header.getName().equalsIgnoreCase("Date"))
            .map(header -> header.getName() + ": " + header.getValue())
            .map(header -> header.replaceAll("=(\\d+\\.)?[A-Za-z0-9_-]{43}", "=SECRET"))
            .sorted()
            .toList();
    var body =
        answer.contentType().equals("application/pdf")
            ? answer.asByteArray().length + " bytes"
            : answer
                .asString()
                // A day after the file was added. Each of these browsers adds its own later.
                .replaceAll("\"keptUntil\":\"[0-9TZ:.-]+\"", "\"keptUntil\":\"LATER\"");
    return (answer.statusCode() + "\n" + String.join("\n", headers) + "\n" + body)
        .replace(own.link(), "LINK");
  }

  /** Its text, and every name, string and stream in it. */
  private static String everythingIn(byte[] pdf) throws IOException {
    try (var document = Loader.loadPDF(pdf)) {
      var all = new StringBuilder(new PDFTextStripper().getText(document));
      all.append(new String(pdf, StandardCharsets.ISO_8859_1));
      for (var key : document.getDocument().getXrefTable().keySet()) {
        add(all, document.getDocument().getObjectFromPool(key).getObject());
      }
      add(all, document.getDocument().getTrailer());
      // A line can end inside a name.
      return all + all.toString().replaceAll("\\s+", " ");
    }
  }

  private static void add(StringBuilder all, COSBase thing) throws IOException {
    switch (thing) {
      case COSString text -> all.append(text.getString()).append('\n');
      case COSName name -> all.append(name.getName()).append('\n');
      case COSArray list -> {
        for (var one : list) {
          add(all, one);
        }
      }
      case COSDictionary dictionary -> {
        for (var entry : dictionary.entrySet()) {
          all.append(entry.getKey().getName()).append('\n');
          add(all, entry.getValue());
        }
        if (dictionary instanceof COSStream stream) {
          try (var content = stream.createInputStream()) {
            all.append(new String(content.readAllBytes(), StandardCharsets.ISO_8859_1));
          }
        }
      }
      case null, default -> {}
    }
  }
}
