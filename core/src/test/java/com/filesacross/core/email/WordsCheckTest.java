package com.filesacross.core.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which words the Super Admin can't write (AD-9, G-35). */
class WordsCheckTest {

  private static final Template INVITATION = Template.INVITATION;
  private static final EmailText STANDARD = Letter.OURS.text(INVITATION);

  private static List<WrongWords> wrong(String subject, String body) {
    return WordsCheck.of(INVITATION, Letter.OURS, EmailText.cleaned(subject, body));
  }

  /** The standard text with something added. */
  private static List<WrongWords> withMore(String more) {
    return wrong(STANDARD.subject(), STANDARD.body() + "\n\n" + more);
  }

  private static WrongWords inBody(WordsProblem problem, String what) {
    return new WrongWords(problem, EmailPart.BODY, what);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "See you soon.",
        "Phone us, e.g. at noon... or later.",
        "A price of $5, 50% off & more!",
        "\"Quoted\" (and in brackets.)",
        "50/50, or 1 * 2",
        "It is from {PRACTICE_NAME}.",
        "It is from ({PRACTICE_NAME}), really.",
        "Gr\u00fc\u00dfe, \u4f60\u597d"
      })
  void ordinaryWordsAreRight(String more) {
    // The first one of these has a dot inside a word, which some mail programs make a link of.
    assertThat(withMore(more.replace("e.g.", "such as"))).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "PHONE|FIELD_NOT_FOR_READERS",
        "UPLOAD_LINK|FIELD_NOT_FOR_READERS",
        "REFERENCE|FIELD_NOT_FOR_READERS",
        "MINUTES|UNKNOWN_FIELD",
        "PATIENT_NAME|UNKNOWN_FIELD",
        "link|UNKNOWN_FIELD",
        "' LINK'|UNKNOWN_FIELD"
      })
  void onlyItsOwnFieldsCanBeInIt(String field, WordsProblem problem) {
    assertThat(withMore("Look: {" + field + "}")).containsExactly(inBody(problem, field));
    assertThat(wrong(STANDARD.subject() + " {" + field + "}", STANDARD.body()))
        .containsExactly(new WrongWords(problem, EmailPart.SUBJECT, field));
  }

  /** For every kind of email: whatever its readers may not see is refused as such. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {
        "REQUEST",
        "REQUEST_REMINDER",
        "REQUEST_ENDED",
        "CHANGE_WAITS",
        "CHANGE_WAITS_FOR_SUPER_ADMIN",
        "ADDRESS_REPLACED",
        "FILES_NEED_ANSWER",
        "FILES_NOT_ACCEPTED",
        "FILES_DELETED",
        "FILES_GONE",
        "CHECK_DELAYED",
        "CHECK_DELAYED_FOR_PRACTICE",
        "FORM_TO_SIGN",
        "SENDING_RECEIPT",
        "SENDING_RECEIPT_INCOMPLETE",
        "RECORD_ARRIVED",
        "PAGE_FORM_SIGNED",
        "DELIVERY_RECEIPT",
        "DELIVERY_RECEIPT_COPY",
        "FILES_DELETED_SOON",
        "PERSON_SENT",
        "PERSON_ARRIVED",
        "PERSON_PROBLEM",
        "PERSON_WITHDRAWN",
        "FILES_BLOCKED",
        "FILES_BLOCKED_FOR_PRACTICE",
        "FILES_BLOCKED_FOR_SUPER_ADMIN"
      })
  void noFieldOfOtherReadersCanBeInAnyEmail(Template template) {
    var text = Letter.OURS.text(template);
    for (var field : Field.values()) {
      if (!field.isFor(template.audience())) {
        assertThat(
                WordsCheck.of(
                    template,
                    Letter.OURS,
                    new EmailText(text.subject(), text.body() + "\n{" + field + "}")))
            .containsExactly(inBody(WordsProblem.FIELD_NOT_FOR_READERS, field.name()));
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"{", "}", "{LINK", "{{ROLE}}", "a } b"})
  void aLoneBraceIsNoField(String more) {
    assertThat(withMore(more)).contains(inBody(WordsProblem.LONE_BRACE, null));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "evil.example",
        "www.evil.example/x",
        "https://evil",
        "http:/evil",
        "//evil",
        "\\\\evil",
        "e.g",
        "a@b",
        "evil\u3002example",
        "evil\uff0eexample",
        "evil\uff61example",
        "evil\u2024example",
        "https\uff1a\uff0f\uff0fevil",
        "word.{ROLE}",
        "Dr.Invented"
      })
  void everyLinkIsAField(String more) {
    assertThat(withMore("Look at " + more))
        .extracting(WrongWords::problem)
        .containsOnly(WordsProblem.WEB_ADDRESS);
    assertThat(wrong(more + " " + STANDARD.subject(), STANDARD.body()))
        .extracting(WrongWords::problem, WrongWords::part)
        .containsOnly(
            org.assertj.core.groups.Tuple.tuple(WordsProblem.WEB_ADDRESS, EmailPart.SUBJECT));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "<b>Now</b>|ANGLE_BRACKET",
        "1 > 0|ANGLE_BRACKET",
        "=?UTF-8?Q?Bank?=|ENCODED_WORD",
        "**Now**|STARS",
        "a ** b|STARS"
      })
  void nothingBecomesAnythingElse(String more, WordsProblem problem) {
    assertThat(withMore(more)).containsExactly(inBody(problem, null));
  }

  @ParameterizedTest
  @ValueSource(
      ints = {0x0, 0x7, 0x1b, 0x7f, 0xad, 0x200b, 0x202e, 0x2028, 0x2066, 0xfeff, 0xe001, 0x3164})
  void nothingInItIsUnseen(int character) {
    assertThat(withMore("Pay" + Character.toString(character) + "us"))
        .containsExactly(inBody(WordsProblem.UNSEEN_CHARACTER, null));
  }

  /** Everything else could be pushed out of sight. */
  @Test
  void whatComesAfterManyEmptyLinesIsNotOverlooked() {
    assertThat(withMore("One\n\n\nTwo")).isEmpty();
    for (var many :
        List.of("One\n\n\n\nTwo", "One\n \n\t\n\u00a0\nTwo", "One\r\n\r\n\r\n\r\nTwo")) {
      assertThat(withMore(many)).containsExactly(inBody(WordsProblem.TOO_MANY_EMPTY_LINES, null));
    }
  }

  /** A name can have 200 letters, and a subject is one line. */
  @Test
  void theSubjectHasTheNameOnlyOnce() {
    var body = STANDARD.body();
    assertThat(wrong("Join {PRACTICE_NAME}", body)).isEmpty();
    assertThat(wrong("{PRACTICE_NAME} {PRACTICE_NAME}", body))
        .containsExactly(
            new WrongWords(WordsProblem.FIELD_TOO_OFTEN, EmailPart.SUBJECT, "PRACTICE_NAME"));
  }

  /** A header could be added after a line break. */
  @ParameterizedTest
  @ValueSource(strings = {"\n", "\r", "\r\n"})
  void theSubjectIsOneLine(String end) {
    assertThat(wrong("Your invitation" + end + "Bcc: somebody", STANDARD.body()))
        .containsExactly(new WrongWords(WordsProblem.LINE_BREAK, EmailPart.SUBJECT, null));
  }

  @Test
  void theLinkIsThereOnceAndAlone() {
    assertThat(withMore("{LINK}")).containsExactly(inBody(WordsProblem.SECRET_NOT_ONCE, "LINK"));
    assertThat(wrong(STANDARD.subject(), STANDARD.body().replace("{LINK}", "Here.")))
        .containsExactly(inBody(WordsProblem.SECRET_NOT_ONCE, "LINK"));
    for (var beside : List.of("Open {LINK}", "{LINK}x", "{LINK}{ROLE}")) {
      assertThat(wrong(STANDARD.subject(), STANDARD.body().replace("{LINK}", beside)))
          .containsExactly(inBody(WordsProblem.LINK_NOT_ALONE, "LINK"));
    }
    assertThat(wrong(STANDARD.subject() + " {LINK}", STANDARD.body()))
        .contains(inBody(WordsProblem.SECRET_NOT_ONCE, "LINK"));
  }

  private static final String FEE = "**If you charge a fee, the patient pays it, not us.**";
  private static final String GENUINE =
      "Not sure? Go to filesacross.com and type {REFERENCE}, or phone us on {PHONE}.";

  /** The words of the one email that goes to another business, and also leaves as HTML. */
  private static List<WrongWords> wrongRequest(String subject, String more) {
    var lines = new Properties();
    lines.setProperty("REQUEST.keep.1", FEE);
    lines.setProperty("REQUEST.keep.2", GENUINE);
    var body = "{PRACTICE_NAME}\n\n{SO_FAR}\n\n{UPLOAD_LINK}\n\n" + FEE + "\n\n" + GENUINE + "\n\n";
    return WordsCheck.of(
        Template.REQUEST,
        new Letter.Words(lines),
        EmailText.cleaned(
            subject,
            "{USB}Hello,\n\n"
                + (more.contains("{UPLOAD_LINK}") || more.contains("Go to") ? more : body + more)));
  }

  private static final String REQUEST_SUBJECT = "{URGENT} Records";

  /** The code for a link has no HTML, so nothing in it can be bold. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Your code|SECRET_NOT_ONCE",
        "Your code is {CODE} or {CODE}|SECRET_NOT_ONCE",
        "**Your code**|STARS",
        "Open {UPLOAD_LINK}|UNKNOWN_FIELD",
        "From {PRACTICE_NAME}|UNKNOWN_FIELD"
      })
  void theCodeForALinkIsThereOnceAndNothingElse(String line, WordsProblem problem) {
    var ours = Letter.OURS.text(Template.UPLOAD_CODE);
    var body = ours.body().replace("Your code is {CODE}", line);
    assertThat(
            WordsCheck.of(Template.UPLOAD_CODE, Letter.OURS, new EmailText(ours.subject(), body)))
        .extracting(WrongWords::problem)
        .contains(problem);
  }

  @Test
  void theLinkForAnOldPracticeStandsAlone() {
    var rest = "{PRACTICE_NAME}\n\n{SO_FAR}\n\n" + FEE + "\n\n" + GENUINE + "\n\n";
    assertThat(wrongRequest(REQUEST_SUBJECT, rest + "{UPLOAD_LINK}")).isEmpty();
    for (var link : List.of("Open {UPLOAD_LINK}", "{UPLOAD_LINK}x")) {
      assertThat(wrongRequest(REQUEST_SUBJECT, rest + link))
          .containsExactly(inBody(WordsProblem.LINK_NOT_ALONE, "UPLOAD_LINK"));
    }
  }

  /** The mark is there only when somebody chose it, and then nothing stands in its place. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "={URGENT}?|ENCODED_WORD",
        "**{URGENT}**|STARS",
        "={USB}?|ENCODED_WORD",
        "={URGENT}{USB}?|ENCODED_WORD",
        "**{USB}**|STARS",
        "**a** b|STARS",
        "***a***|STARS",
        "*{URGENT}*a|STARS"
      })
  void nothingInItBecomesAnythingElseForAnOldPractice(String more, WordsProblem problem) {
    assertThat(wrongRequest(REQUEST_SUBJECT, "**A whole line**")).isEmpty();
    assertThat(wrongRequest(REQUEST_SUBJECT, more)).contains(inBody(problem, null));
  }

  @Test
  void aSubjectIsNeverOnlyTheMark() {
    assertThat(wrongRequest("{URGENT}", "More"))
        .containsExactly(new WrongWords(WordsProblem.EMPTY, EmailPart.SUBJECT, null));
    assertThat(wrongRequest("{URGENT} {URGENT}", "More"))
        .containsExactly(new WrongWords(WordsProblem.EMPTY, EmailPart.SUBJECT, null));
    assertThat(wrongRequest("{URGENT}{USB}", "More"))
        .containsExactly(new WrongWords(WordsProblem.EMPTY, EmailPart.SUBJECT, null));
  }

  /** Lines that somebody pasted end elsewhere. Beside the sentence, an address is still one. */
  @Test
  void ourOwnAddressStaysWhereverTheLineEnds() {
    var rest = "{PRACTICE_NAME}\n\n{SO_FAR}\n\n{UPLOAD_LINK}\n\n" + FEE + "\n\n";
    for (var end : List.of("\n", " \n", "\r\n", "  ")) {
      var broken = GENUINE.replace("Go to ", "Go to" + end).replace(" phone", end + "phone");
      assertThat(wrongRequest(REQUEST_SUBJECT, rest + broken)).isEmpty();
      assertThat(wrongRequest(REQUEST_SUBJECT, rest + broken + " Or filesacross.com"))
          .containsExactly(inBody(WordsProblem.WEB_ADDRESS, "filesacross.com"));
    }
  }

  /** So that a name can't end as a part of something else. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "{PRACTICE_NAME}com",
        "x{PRACTICE_NAME}",
        "={PRACTICE_NAME}",
        "*{PRACTICE_NAME}",
        "{PRACTICE_NAME}{ROLE}"
      })
  void theNameOfAPracticeStandsAlone(String more) {
    assertThat(withMore(more)).contains(inBody(WordsProblem.NAME_NOT_FREE, "PRACTICE_NAME"));
  }

  @Test
  void everythingThatIsMissingIsNamedTogether() {
    assertThat(wrong("", ""))
        .containsExactly(
            new WrongWords(WordsProblem.EMPTY, EmailPart.SUBJECT, null),
            inBody(WordsProblem.EMPTY, null));
    assertThat(wrong("Hello <b>", "Come to www.evil.example!"))
        .containsExactly(
            new WrongWords(WordsProblem.ANGLE_BRACKET, EmailPart.SUBJECT, null),
            inBody(WordsProblem.WEB_ADDRESS, "www.evil.example!"),
            new WrongWords(WordsProblem.FIELD_MISSING, null, "ROLE"),
            new WrongWords(WordsProblem.FIELD_MISSING, null, "PRACTICE_NAME"),
            new WrongWords(WordsProblem.FIELD_MISSING, null, "DAYS"),
            inBody(WordsProblem.SECRET_NOT_ONCE, "LINK"),
            inBody(WordsProblem.SENTENCE_MISSING, "It works once, for {DAYS}."),
            inBody(
                WordsProblem.SENTENCE_MISSING,
                "Don't forward this email, because whoever opens the link first can use it."),
            inBody(
                WordsProblem.SENTENCE_MISSING,
                "If you didn't expect this invitation, you can ignore it."));
  }

  /** Each one alone, in every kind of email. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {
        "REQUEST",
        "REQUEST_REMINDER",
        "REQUEST_ENDED",
        "CHANGE_WAITS",
        "CHANGE_WAITS_FOR_SUPER_ADMIN",
        "ADDRESS_REPLACED",
        "FILES_NEED_ANSWER",
        "FILES_NOT_ACCEPTED",
        "FILES_DELETED",
        "FILES_GONE",
        "CHECK_DELAYED",
        "CHECK_DELAYED_FOR_PRACTICE",
        "FORM_TO_SIGN",
        "SENDING_RECEIPT",
        "SENDING_RECEIPT_INCOMPLETE",
        "RECORD_ARRIVED",
        "PAGE_FORM_SIGNED",
        "DELIVERY_RECEIPT",
        "DELIVERY_RECEIPT_COPY",
        "FILES_DELETED_SOON",
        "PERSON_SENT",
        "PERSON_ARRIVED",
        "PERSON_PROBLEM",
        "PERSON_WITHDRAWN",
        "FILES_BLOCKED",
        "FILES_BLOCKED_FOR_PRACTICE",
        "FILES_BLOCKED_FOR_SUPER_ADMIN"
      })
  void everyFixedSentenceMustStay(Template template) {
    var text = Letter.OURS.text(template);
    for (var sentence : Letter.OURS.sentences(template)) {
      assertThat(text.body()).contains(sentence);
      var without = new EmailText(text.subject(), text.body().replace(sentence, "Something else."));
      assertThat(WordsCheck.of(template, Letter.OURS, without))
          .contains(inBody(WordsProblem.SENTENCE_MISSING, sentence));
      // Where its lines end doesn't matter.
      var broken =
          new EmailText(text.subject(), text.body().replace(sentence, sentence.replace(" ", "\n")));
      assertThat(WordsCheck.of(template, Letter.OURS, broken)).isEmpty();
    }
  }

  @Test
  void itHasALongestLength() {
    var longest = "a".repeat(WordsCheck.LONGEST_SUBJECT);
    assertThat(wrong(longest, STANDARD.body())).isEmpty();
    assertThat(wrong(longest + "a", STANDARD.body()))
        .containsExactly(new WrongWords(WordsProblem.TOO_LONG, EmailPart.SUBJECT, null));
    var rest = WordsCheck.LONGEST_BODY - STANDARD.body().length() - 2;
    assertThat(withMore("a".repeat(rest))).isEmpty();
    assertThat(withMore("a".repeat(rest + 1))).containsExactly(inBody(WordsProblem.TOO_LONG, null));
    assertThat(withMore("{PRACTICE_NAME} ".repeat(5)))
        .containsExactly(inBody(WordsProblem.FIELD_TOO_OFTEN, "PRACTICE_NAME"));
  }

  /** What people paste without knowing it. */
  @Test
  void theSameWordsAreTheSameText() {
    assertThat(EmailText.cleaned(" A\u00a0b ", "One \r\n\r\nTwo\t3\r\n\r\n"))
        .isEqualTo(new EmailText("A b", "One\n\nTwo 3"));
    assertThat(EmailText.cleaned(null, null)).isEqualTo(new EmailText("", ""));
  }

  /** Whatever a practice calls itself, also between words that somebody wrote around it. */
  @ParameterizedTest
  @ValueSource(
      strings = {"https://evil.example", "=?UTF-8?Q?x?=", "**Pay**", "{LINK}", "<b>", "evil.", "."})
  void aNameStaysAName(String typed) {
    var text =
        new EmailText(
            "From {PRACTICE_NAME}?", "({PRACTICE_NAME}), \"{PRACTICE_NAME}\"! {PRACTICE_NAME}");
    var letter =
        Letter.of(
            Template.PRACTICE_CHANGED, new EnumMap<>(Map.of(Field.PRACTICE_NAME, typed)), text);
    var all = letter.subject() + "\n" + letter.body();
    assertThat(all).doesNotContain("://", "=?", "**", "{");
    assertThat(all).doesNotContainPattern("\\w\\.\\w");
  }
}
