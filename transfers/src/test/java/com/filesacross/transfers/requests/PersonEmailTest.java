package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * What a Patient, or whoever signed, hears of and with which words (FR-24). TemplateTest has the
 * rules for all emails, and EmailWordsTest checks the fixed sentences.
 */
class PersonEmailTest {

  /** Everything that a mail program could make a link of: "http://", "www." or "word.word". */
  private static final Pattern LINK_LIKE = Pattern.compile("\\S*(://|\\w\\.+\\w|@)\\S*");

  private static final String END =
      """
      Please don't send medical details or a copy of an ID by email. We never ask for money or \
      card details by email.

      Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number on our \
      website.

      Thank you,
      Invented Hill Clinic\
      """;

  private static Letter letter(PatientMessage message, String practice, String which) {
    var template = PatientMessages.templateOf(message);
    return Wordings.example(
        template,
        Map.of(
            Field.PRACTICE_NAME,
            practice,
            Field.PHONE,
            FormWords.grouped("0255501199"),
            Field.WHICH,
            which),
        PatientMessages.WORDS.text(template));
  }

  private static void assertSays(PatientMessage message, String which, String news) {
    var letter = letter(message, "Invented Hill Clinic", which);
    assertThat(letter.subject()).isEqualTo("A message from Invented Hill Clinic");
    assertThat(letter.body())
        .isEqualTo(
            "Hello,\n\nThis is a message from Invented Hill Clinic.\n\n" + news + "\n\n" + END);
  }

  /** The whole of each, so nothing else can get in without somebody seeing it here. */
  @Test
  void eachSaysOnlyThis() {
    assertSays(
        PatientMessage.SENT,
        PatientMessages.ONLY_ONE,
        """
        We have sent your request for records to the other practice. You don't need to do anything.

        That practice may contact you about a fee. You pay any fee directly to it, never to us.\
        """);
    assertSays(
        PatientMessage.ARRIVED,
        PatientMessages.ONLY_ONE,
        "The records for your request have arrived. You don't need to do anything.");
    assertSays(
        PatientMessage.PROBLEM,
        PatientMessages.ONLY_ONE,
        "There is a problem with your request. Please phone us on (02) 5550 1199.");
    assertSays(
        PatientMessage.WITHDRAWN,
        PatientMessages.ONLY_ONE,
        "As you asked, your request for records was withdrawn. If you didn't ask for this, please"
            + " phone us on (02) 5550 1199.");
  }

  /** Without saying how many. */
  @Test
  void ofSeveralItSaysOnlyThatItIsOne() {
    assertSays(
        PatientMessage.SENT,
        PatientMessages.ONE_OF_SEVERAL,
        """
        We have sent one of your requests for records to the other practice. You don't need to do \
        anything.

        That practice may contact you about a fee. You pay any fee directly to it, never to us.\
        """);
    assertSays(
        PatientMessage.ARRIVED,
        PatientMessages.ONE_OF_SEVERAL,
        "The records for one of your requests have arrived. You don't need to do anything.");
    assertSays(
        PatientMessage.PROBLEM,
        PatientMessages.ONE_OF_SEVERAL,
        "There is a problem with one of your requests. Please phone us on (02) 5550 1199.");
    assertSays(
        PatientMessage.WITHDRAWN,
        PatientMessages.ONE_OF_SEVERAL,
        "As you asked, one of your requests for records was withdrawn. If you didn't ask for this,"
            + " please phone us on (02) 5550 1199.");
  }

  /** Not even ours: people learn that a real one has no link. */
  @ParameterizedTest
  @EnumSource(PatientMessage.class)
  void noneHasALink(PatientMessage message) {
    for (var typed : new String[] {"Invented Hill Clinic", "www.evil.example", "https://a.b/c"}) {
      var letter = letter(message, typed, PatientMessages.ONE_OF_SEVERAL);
      assertThat(LINK_LIKE.matcher(letter.subject() + " " + letter.body()).results()).isEmpty();
    }
  }

  /** Written by hand from the requirements. Whatever isn't here tells nobody. */
  private static final Map<String, PatientMessage> DUE =
      Map.of(
          "SENT",
          PatientMessage.SENT,
          "COMPLETE",
          PatientMessage.ARRIVED,
          "REFUSED",
          PatientMessage.PROBLEM,
          "CLOSED EXPIRED",
          PatientMessage.PROBLEM,
          "CLOSED NOT_SENT_IN_TIME",
          PatientMessage.PROBLEM,
          "CLOSED CLOSED_BY_STAFF",
          PatientMessage.PROBLEM,
          "CLOSED WITHDRAWN",
          PatientMessage.WITHDRAWN);

  /** For every change that is possible at all, with every reason. */
  @Test
  void everyChangeTellsThisOrNothing() {
    var found = new TreeMap<String, PatientMessage>();
    for (var change : StatusTable.ALL) {
      var to = change.to();
      // For one that is opened again, the reasons are those of its end.
      if (to != Status.CLOSED) {
        assertThat(PatientMessages.dueFor(to, null)).isEqualTo(DUE.get(to.name()));
        found.put(to.name(), DUE.get(to.name()));
        continue;
      }
      for (var reason : change.reasons()) {
        var name = to + " " + reason;
        assertThat(PatientMessages.dueFor(to, reason)).as(name).isEqualTo(DUE.get(name));
        found.put(name, DUE.get(name));
      }
    }
    assertThat(found.keySet()).containsAll(DUE.keySet());
    assertThat(found).hasSize(Status.values().length - 1 + ClosedReason.values().length);
  }

  @Test
  void eachMessageHasAnEmailOfItsOwn() {
    assertThat(Arrays.stream(PatientMessage.values()).map(PatientMessages::templateOf))
        .containsExactly(
            Template.PERSON_SENT,
            Template.PERSON_ARRIVED,
            Template.PERSON_PROBLEM,
            Template.PERSON_WITHDRAWN);
  }
}
