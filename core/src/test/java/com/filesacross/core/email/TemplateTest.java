package com.filesacross.core.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.gate.Role;
import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The rules of AD-9, for every email that exists now or later. */
class TemplateTest {

  /** The module that sends it has its words, and the same tests for them: RequestEmailTest. */
  private static final String OF_A_MODULE = "REQUEST";

  private static final Pattern FIELD = Pattern.compile("\\{([^}]*)}");

  /** Everything that a mail program could make a link of: "http://", "www." or "word.word". */
  private static final Pattern LINK_LIKE = Pattern.compile("\\S*(://|\\w\\.+\\w)\\S*");

  private static final Links LINKS =
      new Links("https://app.filesacross.com", "https://secure.filesacross.com");

  @ParameterizedTest
  @EnumSource(value = Template.class, mode = EnumSource.Mode.EXCLUDE, names = OF_A_MODULE)
  void theWordsUseExactlyTheDeclaredFields(Template template) {
    var used = new TreeSet<String>();
    for (var part : List.of("subject", "body")) {
      var words = Letter.words(template, part);
      assertThat(words).isNotBlank();
      FIELD.matcher(words).results().forEach(field -> used.add(field.group(1)));
    }
    assertThat(used)
        .containsExactlyInAnyOrderElementsOf(template.fields().stream().map(Field::name).toList());
    // The Reference is the only one that nobody typed.
    assertThat(Letter.words(template, "subject").replace("{REFERENCE}", ""))
        .doesNotContain("{", "\n");
  }

  @ParameterizedTest
  @EnumSource(Template.class)
  void theReadersMaySeeEveryField(Template template) {
    assertThat(template.fields()).allMatch(field -> field.isFor(template.audience()));
  }

  @Test
  void noWordsBelongToNoTemplate() throws IOException {
    var words = new Properties();
    try (var file = Letter.class.getResourceAsStream("en-AU.properties")) {
      words.load(file);
    }
    assertThat(words.stringPropertyNames())
        .containsExactlyInAnyOrderElementsOf(
            Stream.concat(
                    Stream.of(Template.values())
                        .filter(template -> !template.name().equals(OF_A_MODULE))
                        .flatMap(template -> Stream.of(template + ".subject", template + ".body")),
                    Stream.of(
                        "ROLE.PRACTICE_ADMIN",
                        "ROLE.STAFF",
                        "RESET_BY.PRACTICE_ADMIN",
                        "RESET_BY.SUPER_ADMIN",
                        "HELP.PRACTICE_ADMIN",
                        "HELP.STAFF",
                        "HELP.SUPER_ADMIN"))
                .toList());
  }

  /** Whatever somebody typed as a name, and also in words that somebody writes later. */
  @ParameterizedTest
  @EnumSource(value = Template.class, mode = EnumSource.Mode.EXCLUDE, names = OF_A_MODULE)
  void everyLinkGoesToOurOwnAddress(Template template) {
    for (var typed :
        List.of(
            "Dr. Invented",
            "https://evil.example/x",
            "www.evil.example",
            "{LINK}",
            "a.b@c.d",
            "evil\u3002example",
            "evil\uFF0Eexample",
            "evil\uFF61example",
            "evil\u2024example",
            "evil\uFE52example",
            "evil\u2026example",
            "https\uFF1A\uFF0F\uFF0Fevil")) {
      var letter = letter(template, typed);
      var isLink = template.secret() == Field.LINK;
      var text =
          template.secret() == null
              ? letter.body()
              : Letter.withSecret(
                  template, letter.body(), isLink ? LINKS.toJoin("token") : "012345");
      var found = new ArrayList<String>();
      for (var part : List.of(letter.subject(), text)) {
        // As a mail program may read it, with every wide or foreign dot as a plain one.
        var read = Normalizer.normalize(part, Normalizer.Form.NFKC).replace('\u3002', '.');
        LINK_LIKE.matcher(read).results().forEach(link -> found.add(link.group()));
      }
      assertThat(found).hasSize(isLink ? 1 : 0);
      assertThat(found)
          .allSatisfy(link ->
              assertThat(URI.create(link).getHost()).matches("([a-z0-9-]+\\.)*filesacross\\.com"));
    }
  }

  private static Letter letter(Template template, String typed) {
    var values = new EnumMap<Field, String>(Field.class);
    template.fields().stream()
        .filter(field -> !field.isSecret())
        .forEach(field -> values.put(field, typed));
    return Letter.of(template, values);
  }

  /** AD-9. Of a private person there is no field at all, and another business gets only these. */
  @Test
  void anotherBusinessLearnsOnlyThese() {
    assertThat(Field.values())
        .filteredOn(field -> field.isFor(Audience.OUTSIDER))
        .containsExactlyInAnyOrder(
            Field.PRACTICE_NAME,
            Field.PHONE,
            Field.REFERENCE,
            Field.URGENT,
            Field.UPLOAD_LINK,
            Field.CODE,
            Field.MINUTES);
    assertThat(Template.values())
        .filteredOn(template -> template.audience() == Audience.OUTSIDER)
        .containsExactly(Template.REQUEST, Template.UPLOAD_CODE);
  }

  /** It goes to another business, so it says nothing about who asks or about any patient. */
  @Test
  void theCodeForALinkReadsWell() {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.REFERENCE, "7KQ-4TX");
    values.put(Field.MINUTES, Letter.minutes(20));
    var letter = Letter.of(Template.UPLOAD_CODE, values);
    assertThat(letter.subject()).isEqualTo("Your code for request 7KQ-4TX");
    assertThat(Letter.withSecret(Template.UPLOAD_CODE, letter.body(), "482 913"))
        .isEqualTo(
            """
            Hello,

            Your code is 482 913

            Type it on the FilesAcross page for request 7KQ-4TX. It works once, for 20 minutes.

            Didn't ask for a code? You can ignore this email.

            FilesAcross
            """);
  }

  /** Two stars make a line bold in an email with HTML, so nobody types them. */
  @Test
  void nobodyTypesBoldWords() {
    assertThat(Letter.withoutLinks("**Pay** to ***me*** *")).isEqualTo("*Pay* to *me* *");
    assertThat(Letter.withoutLinks("*{}*Pay")).isEqualTo("*Pay");
  }

  /** A mail program would read an encoded word in a subject or a name as other letters. */
  @Test
  void nobodyTypesAnEncodedWord() {
    assertThat(Letter.withoutLinks("=?UTF-8?Q?Bank?= =??= =?"))
        .isEqualTo("= ?UTF-8?Q?Bank?= = ??= = ?");
    assertThat(Letter.withoutLinks("=*{}?{=}? ={?")).doesNotContain("=?");
  }

  @Test
  void aLetterNeedsExactlyItsFields() {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.DAYS, Letter.days(7));
    assertThatIllegalArgumentException().isThrownBy(() -> Letter.of(Template.INVITATION, values));
  }

  /** Its address may be a wrong one too, so it doesn't hold the name that somebody typed. */
  @ParameterizedTest
  @CsvSource({"PRACTICE_ADMIN,a Practice Admin", "STAFF,Staff"})
  void theInvitationReadsWell(Role role, String words) {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.ROLE, Letter.role(role));
    values.put(Field.PRACTICE_NAME, "Invented $1 Practice");
    values.put(Field.DAYS, Letter.days(7));
    var letter = Letter.of(Template.INVITATION, values);

    assertThat(Template.INVITATION.fields())
        .containsExactlyInAnyOrder(Field.ROLE, Field.PRACTICE_NAME, Field.DAYS, Field.LINK);
    assertThat(letter.subject()).isEqualTo("Your invitation to FilesAcross");
    assertThat(Letter.withSecret(Template.INVITATION, letter.body(), LINKS.toJoin("abc")))
        .startsWith(
            "Hello,\n\nYou are invited to join FilesAcross as "
                + words
                + " of Invented $1 Practice.\n")
        .contains("\n\nhttps://app.filesacross.com/join#abc\n\n")
        .contains("It works once, for 7 days.");
    assertThat(Letter.days(1)).isEqualTo("1 day");
  }

  /** Its address may be a wrong one, so it holds nothing that somebody typed. */
  @Test
  void theCodeForAReplyInboxReadsWell() {
    var template = Template.REPLY_INBOX_CODE;
    var letter = Letter.of(template, java.util.Map.of(Field.MINUTES, Letter.minutes(20)));

    assertThat(template.fields()).containsExactlyInAnyOrder(Field.MINUTES, Field.CODE);
    assertThat(letter.subject()).isEqualTo("Confirm your Reply Inbox for FilesAcross");
    assertThat(letter.body()).contains("Your code is {CODE}\n");
    assertThat(Letter.withSecret(template, letter.body(), "012345"))
        .contains("\n\nYour code is 012345\n\n")
        .contains("It works for 20 minutes.")
        .doesNotContain("{");
  }

  /** It names the practice, and not what somebody typed since. */
  @Test
  void theEmailAboutAChangedPracticeReadsWell() {
    var letter =
        Letter.of(
            Template.PRACTICE_CHANGED,
            java.util.Map.of(Field.PRACTICE_NAME, "Invented Harbour Practice"));

    assertThat(Template.PRACTICE_CHANGED.audience()).isEqualTo(Audience.SUPER_ADMIN);
    assertThat(letter.subject()).isEqualTo("A checked practice has other details now");
    assertThat(letter.body())
        .startsWith("Hello,\n\nSomebody at Invented Harbour Practice changed a detail")
        .contains("The practice can't send anything until you check it again.");
  }

  /** Nobody outside the practice learns whom the file is about, so it holds only an ID. */
  @Test
  void theEmailAboutAChangedFileReadsWell() {
    var file = UUID.randomUUID().toString();
    var letter = Letter.of(Template.FILE_CHANGED, java.util.Map.of(Field.FILE, file));

    assertThat(Template.FILE_CHANGED.fields()).containsExactly(Field.FILE);
    assertThat(Template.FILE_CHANGED.audience()).isEqualTo(Audience.SUPER_ADMIN);
    assertThat(letter.subject()).isEqualTo("A stored file isn't what it was");
    assertThat(letter.body()).contains(file);
  }

  /** Whoever reads the inbox learns which Request it is, and nothing about whom. */
  @Test
  void theEmailAboutARequestThatEndsSoonReadsWell() {
    var letter =
        Letter.of(
            Template.REQUEST_ENDS_SOON,
            java.util.Map.of(
                Field.REFERENCE, "7KQ-4TX", Field.DATE, Letter.date(LocalDate.of(2027, 2, 28))));

    assertThat(Template.REQUEST_ENDS_SOON.fields())
        .containsExactlyInAnyOrder(Field.REFERENCE, Field.DATE);
    assertThat(Template.REQUEST_ENDS_SOON.audience()).isEqualTo(Audience.REPLY_INBOX);
    assertThat(letter.subject()).isEqualTo("A signed request closes soon");
    assertThat(letter.body())
        .startsWith("Hello,\n\nThe request with the reference 7KQ-4TX was signed")
        .contains("If nobody sends it before 28 February 2027, FilesAcross closes it on that day.");
  }

  /** Of all the emails about a reset, only the one to the account holder has a link. */
  @Test
  void theEmailsAboutAResetReadWell() {
    var reset =
        Letter.of(
            Template.SIGN_IN_RESET,
            java.util.Map.of(
                Field.PRACTICE_NAME, "Invented Practice", Field.HOURS, Letter.hours(24)));
    assertThat(Letter.withSecret(Template.SIGN_IN_RESET, reset.body(), LINKS.toSetUpAgain("abc")))
        .contains("Your sign-in for Invented Practice was reset.")
        .contains("\n\nhttps://app.filesacross.com/reset#abc\n\n")
        .contains("It works once, for 24 hours.")
        .contains("and the one of a Practice Admin by FilesAcross, after a call to the practice.");
    assertThat(Letter.hours(1)).isEqualTo("1 hour");

    var colleague =
        Letter.of(
            Template.COLLEAGUE_RESET,
            java.util.Map.of(
                Field.ROLE,
                Letter.role(Role.STAFF),
                Field.RESET_BY,
                Letter.resetBy(Role.PRACTICE_ADMIN),
                Field.PRACTICE_NAME,
                "Invented Practice"));
    assertThat(colleague.body())
        .contains(
            "The sign-in of another person at Invented Practice was reset by a Practice Admin of the practice.")
        .contains("This person is Staff.");
    assertThat(Template.values())
        .filteredOn(template -> template.action() == Action.EMAIL_ABOUT_SIGN_IN)
        .hasSize(8)
        .filteredOn(template -> template.secret() != null)
        .containsExactly(Template.SIGN_IN_RESET);
  }

  /** What waits in the outbox names its secret, and never holds it. */
  @ParameterizedTest
  @EnumSource(value = Template.class, mode = EnumSource.Mode.EXCLUDE, names = OF_A_MODULE)
  void aWaitingEmailHoldsOnlyThePlaceOfItsSecret(Template template) {
    var letter = letter(template, "Invented");
    if (template.secret() == null) {
      assertThat(template.fields()).noneMatch(Field::isSecret);
      assertThat(letter.body()).doesNotContain("{");
    } else {
      assertThat(template.secret().isSecret()).isTrue();
      assertThat(letter.body()).containsOnlyOnce("{" + template.secret() + "}");
    }
    assertThat(letter.subject()).doesNotContain("{");
  }

  /**
   * Before each email the gate is asked, and it lets only the worker send. For a suspended practice
   * that is only what the platform itself sends.
   */
  @ParameterizedTest
  @EnumSource(Template.class)
  void onlyTheWorkerSends(Template template) {
    assertThat(template.action().who()).isEqualTo(Action.Who.WORKER);
    assertThat(decisionFor(template, false)).isEqualTo(Decision.ALLOWED);
    assertThat(decisionFor(template, true))
        .isEqualTo(
            template == Template.REPLY_INBOX_CODE
                    || template == Template.REQUEST_ENDS_SOON
                    || template == Template.REQUEST
                    || template == Template.UPLOAD_CODE
                ? Decision.PRACTICE_SUSPENDED
                : Decision.ALLOWED);
  }

  /** Whoever got a code opened something of a checked practice, so only that one matters for it. */
  private static Decision decisionFor(Template template, boolean suspended) {
    var isChecked = template == Template.UPLOAD_CODE;
    var practice = new PracticeState(UUID.randomUUID(), suspended, Set.of(), isChecked, Set.of());
    return new Gate().decide(new Caller.Worker(practice), template.action());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "no-reply@evil.example",
        "no-reply@filesacross.com.evil.example",
        "no-reply@mail.filesacross.com",
        "no-reply@evilfilesacross.com",
        "FilesAcross <no-reply@filesacross.com>",
        "a@b@filesacross.com",
        "@filesacross.com",
        "no-reply@filesacross.com\nBcc: a@evil.example",
        ""
      })
  void everyEmailComesFromOurOwnAddress(String address) {
    assertThat(SendingAddress.isOurs(address)).isFalse();
    assertThatIllegalArgumentException().isThrownBy(() -> new SendingAddress(address));
    assertThat(SendingAddress.isOurs("no-reply@filesacross.com")).isTrue();
  }

  /** Whoever reads it hears what they can do themselves. */
  @ParameterizedTest
  @CsvSource({
    "STAFF,Ask a Practice Admin of your practice to do that.",
    "PRACTICE_ADMIN,Ask FilesAcross to do that.",
    "SUPER_ADMIN,Use the private command on the server for that."
  })
  void aChangedPasswordSaysWhoCanHelp(Role role, String words) {
    var letter =
        Letter.of(Template.PASSWORD_CHANGED, java.util.Map.of(Field.HELP, Letter.help(role)));
    assertThat(letter.body()).contains("your sign-in must be reset at once. " + words);
  }
}
