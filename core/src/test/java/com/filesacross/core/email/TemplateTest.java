package com.filesacross.core.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.gate.Product;
import com.filesacross.core.gate.Role;
import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The rules of AD-9, for every email that exists now or later. */
class TemplateTest {

  /**
   * The module that sends them has their words, and RequestEmailTest, ChangeEmailTest,
   * FormEmailTest and PersonEmailTest have the same tests.
   */
  private static final String OF_A_MODULE =
      "REQUEST|REQUEST_REMINDER|REQUEST_ENDED|CHANGE_WAITS|CHANGE_WAITS_FOR_SUPER_ADMIN|ADDRESS_REPLACED"
          + "|FILES_NEED_ANSWER|FILES_NOT_ACCEPTED|FILES_DELETED|CHECK_DELAYED|CHECK_DELAYED_FOR_PRACTICE"
          + "|FORM_TO_SIGN|FILES_GONE|SENDING_RECEIPT|SENDING_RECEIPT_INCOMPLETE"
          + "|RECORD_ARRIVED"
          + "|PAGE_FORM_SIGNED"
          + "|DELIVERY_RECEIPT|DELIVERY_RECEIPT_COPY|FILES_DELETED_SOON"
          + "|PERSON_SENT|PERSON_ARRIVED|PERSON_PROBLEM|PERSON_WITHDRAWN"
          + "|FILES_BLOCKED|FILES_BLOCKED_FOR_PRACTICE|FILES_BLOCKED_FOR_SUPER_ADMIN";

  private static final Pattern FIELD = Pattern.compile("\\{([^}]*)}");

  /** Everything that a mail program could make a link of: "http://", "www." or "word.word". */
  private static final Pattern LINK_LIKE = Pattern.compile("\\S*(://|\\w\\.+\\w)\\S*");

  private static final Links LINKS =
      new Links("https://app.filesacross.com", "https://secure.filesacross.com");

  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      mode = EnumSource.Mode.MATCH_NONE,
      names = "^(" + OF_A_MODULE + ")$")
  void theWordsUseExactlyTheDeclaredFields(Template template) {
    var used = new TreeSet<String>();
    for (var part : List.of("subject", "body")) {
      var words = standard(template, part);
      assertThat(words).isNotBlank();
      FIELD.matcher(words).results().forEach(field -> used.add(field.group(1)));
    }
    assertThat(used)
        .containsExactlyInAnyOrderElementsOf(template.fields().stream().map(Field::name).toList());
    // The Reference is the only one that nobody typed.
    assertThat(standard(template, "subject").replace("{REFERENCE}", "")).doesNotContain("{", "\n");
  }

  private static String standard(Template template, String part) {
    var text = Letter.OURS.text(template);
    return part.equals("subject") ? text.subject() : text.body();
  }

  /** What the Super Admin may not write isn't in our own words either. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      mode = EnumSource.Mode.MATCH_NONE,
      names = "^(" + OF_A_MODULE + ")$")
  void theStandardWordsAreRightThemselves(Template template) {
    assertThat(WordsCheck.of(template, Letter.OURS, Letter.OURS.text(template))).isEmpty();
    assertThat(Letter.OURS.sentences(template)).isNotEmpty();
  }

  /** By hand, so that none of them can vanish from the file. RequestEmailTest has the others. */
  @Test
  void everyFixedSentenceIsThere() {
    var link = "Don't forward this email, because whoever opens the link first can use it.";
    var ifYou = "If that was you, you don't have to do anything. If not, ";
    var command = "it at once with the private command on the server.";
    var passkey = ifYou + "somebody else can use your sign-in, so reset " + command;
    var expected =
        Map.ofEntries(
            Map.entry(
                Template.INVITATION,
                List.of(
                    "It works once, for {DAYS}.",
                    link,
                    "If you didn't expect this invitation, you can ignore it.")),
            Map.entry(
                Template.REPLY_INBOX_CODE,
                List.of(
                    "It works for {MINUTES}.",
                    "If you didn't expect this email, you can ignore it. Replies then don't come"
                        + " here.")),
            Map.entry(
                Template.UPLOAD_CODE,
                List.of(
                    "It works once, for {MINUTES}.",
                    "Didn't ask for a code? You can ignore this email.")),
            Map.entry(
                Template.PAGE_CODE,
                List.of(
                    "It works once, for {MINUTES}, in the browser that asked for it.",
                    "Never give this code to anybody, not even on the phone.",
                    "Didn't ask for it? Ignore this email. Nothing happens.")),
            Map.entry(
                Template.PRACTICE_CHANGED,
                List.of("The practice can't send anything until you check it again.")),
            Map.entry(
                Template.FILE_CHANGED,
                List.of("Nobody should rely on this file until you know what happened.")),
            Map.entry(
                Template.SCANS_LATE,
                List.of(
                    "You get this email at most once a day for the same problem, however many files"
                        + " wait.")),
            Map.entry(
                Template.REQUEST_ENDS_SOON,
                List.of(
                    "If nobody sends it before {DATE}, FilesAcross closes it on that day. After"
                        + " that, nobody can send it or open it again, and a new request needs a"
                        + " new signature.")),
            Map.entry(
                Template.LINK_ENDS_SOON,
                List.of(
                    "If nothing arrives before then, the request with the reference {REFERENCE} ends"
                        + " on {DATE}.")),
            Map.entry(
                Template.REQUEST_ANSWERED,
                List.of("There is an answer to the request with the reference {REFERENCE}.")),
            Map.entry(
                Template.SIGN_IN_RESET,
                List.of(
                    "It works once, for {HOURS}.",
                    link,
                    "If you didn't expect this, ask at your practice who wanted it before you open"
                        + " the link.")),
            Map.entry(
                Template.PRACTICE_STILL_SUSPENDED,
                List.of(
                    "Until you end the suspension, nobody at this practice can work with"
                        + " FilesAcross.")),
            Map.entry(
                Template.COLLEAGUE_RESET,
                List.of(
                    "If you know about it, you don't have to do anything. If not, sign in to"
                        + " FilesAcross, open the list of people to see who it is, and talk to that"
                        + " person.")),
            Map.entry(
                Template.SUPER_ADMIN_RESET,
                List.of("If that wasn't you, somebody else can use the server, so act at once.")),
            Map.entry(
                Template.PASSWORD_CHANGED,
                List.of(
                    ifYou
                        + "somebody else knows your password, so your sign-in must be reset at"
                        + " once. {HELP}.")),
            Map.entry(Template.PASSKEY_ADDED, List.of(passkey)),
            Map.entry(Template.PASSKEY_REMOVED, List.of(passkey)),
            Map.entry(
                Template.PASSKEYS_COMPLETE,
                List.of(
                    "If that wasn't you, somebody else can use your sign-in, so reset " + command)),
            Map.entry(
                Template.PASSKEY_COPIED,
                List.of(
                    "If you didn't use any, reset your sign-in at once with the private command on"
                        + " the server.")));
    for (var template : Template.values()) {
      if (!template.name().matches(OF_A_MODULE)) {
        assertThat(Letter.OURS.sentences(template))
            .as(template.name())
            .isEqualTo(expected.get(template));
      }
    }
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
                        .filter(template -> !template.name().matches(OF_A_MODULE))
                        .flatMap(template ->
                            Stream.concat(
                                Stream.of(template + ".subject", template + ".body"),
                                IntStream.rangeClosed(1, Letter.OURS.sentences(template).size())
                                    .mapToObj(number -> template + ".keep." + number))),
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
  @EnumSource(
      value = Template.class,
      mode = EnumSource.Mode.MATCH_NONE,
      names = "^(" + OF_A_MODULE + ")$")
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

  private static Letter of(Template template, Map<Field, String> values) {
    return Letter.of(template, values, Letter.OURS.text(template));
  }

  private static Letter letter(Template template, String typed) {
    var values = new EnumMap<Field, String>(Field.class);
    template.fields().stream()
        .filter(field -> !field.isSecret())
        .forEach(field -> values.put(field, typed));
    return of(template, values);
  }

  /** AD-9. Of a private person there is no field at all, and another business gets only these. */
  @Test
  void anotherBusinessLearnsOnlyThese() {
    assertThat(Field.values())
        .filteredOn(field -> field.isFor(Audience.OUTSIDER))
        .containsExactlyInAnyOrder(
            Field.PRACTICE_NAME,
            Field.PHONE,
            Field.BUSINESS_NAME,
            Field.REFERENCE,
            Field.URGENT,
            Field.USB,
            Field.SO_FAR,
            Field.UPLOAD_LINK,
            Field.CODE,
            Field.MINUTES,
            Field.SENT_AT,
            Field.CONFIRMED_AT,
            Field.NUMBER_OF_FILES,
            Field.BLOCKED_FILES,
            Field.UNTIL,
            Field.ARRIVED_BEFORE);
    assertThat(Template.values())
        .filteredOn(template -> template.audience() == Audience.OUTSIDER)
        .containsExactlyInAnyOrder(
            Template.REQUEST,
            Template.REQUEST_REMINDER,
            Template.REQUEST_ENDED,
            Template.UPLOAD_CODE,
            Template.ADDRESS_REPLACED,
            Template.FILES_NEED_ANSWER,
            Template.FILES_NOT_ACCEPTED,
            Template.FILES_DELETED,
            Template.FILES_GONE,
            Template.CHECK_DELAYED,
            Template.SENDING_RECEIPT,
            Template.SENDING_RECEIPT_INCOMPLETE,
            Template.DELIVERY_RECEIPT);
  }

  /** The address can be a wrong one, so there is no field for whom the form is about. */
  @Test
  void whoeverSignsLearnsOnlyThese() {
    assertThat(Field.values())
        .filteredOn(field -> field.isFor(Audience.SIGNER))
        .containsExactlyInAnyOrder(Field.PRACTICE_NAME, Field.PHONE, Field.DATE, Field.FORM_LINK);
    assertThat(Template.values())
        .filteredOn(template -> template.audience() == Audience.SIGNER)
        .containsExactly(Template.FORM_TO_SIGN);
    assertThat(Template.FORM_TO_SIGN.isFromPractice()).isTrue();
  }

  /** They typed the address themselves, and it can be somebody else's. So neither has a link. */
  @Test
  void whoeverIsAtAPublicPageLearnsOnlyThese() {
    assertThat(Field.values())
        .filteredOn(field -> field.isFor(Audience.PAGE_VISITOR))
        .containsExactlyInAnyOrder(Field.PRACTICE_NAME, Field.PHONE, Field.MINUTES, Field.CODE);
    assertThat(Template.values())
        .filteredOn(template -> template.audience() == Audience.PAGE_VISITOR)
        .containsExactly(Template.PAGE_CODE, Template.PAGE_FORM_SIGNED);
    // The code comes from us, and what happens with the form from the practice.
    assertThat(Template.PAGE_CODE.isFromPractice()).isFalse();
    assertThat(Template.PAGE_FORM_SIGNED.isFromPractice()).isTrue();
  }

  /** The address can be wrong, or others can read the mailbox. So there is no field for more. */
  @Test
  void whoeverARequestIsAboutLearnsOnlyThese() {
    assertThat(Field.values())
        .filteredOn(field -> field.isFor(Audience.PRIVATE_PERSON))
        .containsExactlyInAnyOrder(Field.PRACTICE_NAME, Field.PHONE, Field.WHICH);
    assertThat(Template.values())
        .filteredOn(template -> template.audience() == Audience.PRIVATE_PERSON)
        .containsExactly(
            Template.PERSON_SENT,
            Template.PERSON_ARRIVED,
            Template.PERSON_PROBLEM,
            Template.PERSON_WITHDRAWN)
        .allMatch(Template::isFromPractice)
        .allMatch(template -> template.secret() == null)
        .allMatch(template -> template.fields().size() == 3);
    // Nobody else reads how many requests somebody has.
    assertThat(Audience.values())
        .filteredOn(Field.WHICH::isFor)
        .containsExactly(Audience.PRIVATE_PERSON);
  }

  @Test
  void theCodeOfAPublicPageReadsWell() {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.PRACTICE_NAME, "Invented Hill Clinic");
    values.put(Field.PHONE, "(02) 5550 1199");
    values.put(Field.MINUTES, Letter.minutes(10));
    var letter = Letter.of(Template.PAGE_CODE, values, Letter.OURS.text(Template.PAGE_CODE));
    assertThat(letter.subject()).isEqualTo("Your code to confirm your email address");
    assertThat(Letter.withSecret(Template.PAGE_CODE, letter.body(), "482 913").strip())
        .isEqualTo(
            """
            Hello,

            Your code is 482 913

            Type it on the page with the form of Invented Hill Clinic. It works once, for 10 minutes, \
            in the browser that asked for it.

            Never give this code to anybody, not even on the phone.

            Didn't ask for it? Ignore this email. Nothing happens.

            Questions about the form? Phone Invented Hill Clinic on (02) 5550 1199.

            FilesAcross\
            """);
  }

  /** It goes to another business, so it says nothing about who asks or about any patient. */
  @Test
  void theCodeForALinkReadsWell() {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.REFERENCE, "7KQ-4TX");
    values.put(Field.MINUTES, Letter.minutes(20));
    var letter = Letter.of(Template.UPLOAD_CODE, values, Letter.OURS.text(Template.UPLOAD_CODE));
    assertThat(letter.subject()).isEqualTo("Your code for request 7KQ-4TX");
    assertThat(Letter.withSecret(Template.UPLOAD_CODE, letter.body(), "482 913"))
        .isEqualTo(
            """
            Hello,

            Your code is 482 913

            Type it on the FilesAcross page for request 7KQ-4TX. It works once, for 20 minutes.

            Didn't ask for a code? You can ignore this email.

            FilesAcross\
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
    assertThatIllegalArgumentException().isThrownBy(() -> of(Template.INVITATION, values));
  }

  /** Its address may be a wrong one too, so it doesn't hold the name that somebody typed. */
  @ParameterizedTest
  @CsvSource({"PRACTICE_ADMIN,a Practice Admin", "STAFF,Staff"})
  void theInvitationReadsWell(Role role, String words) {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.ROLE, Letter.role(role));
    values.put(Field.PRACTICE_NAME, "Invented $1 Practice");
    values.put(Field.DAYS, Letter.days(7));
    var letter = of(Template.INVITATION, values);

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
    var letter = of(template, Map.of(Field.MINUTES, Letter.minutes(20)));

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
        of(Template.PRACTICE_CHANGED, Map.of(Field.PRACTICE_NAME, "Invented Harbour Practice"));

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
    var letter = of(Template.FILE_CHANGED, Map.of(Field.FILE, file));

    assertThat(Template.FILE_CHANGED.fields()).containsExactly(Field.FILE);
    assertThat(Template.FILE_CHANGED.audience()).isEqualTo(Audience.SUPER_ADMIN);
    assertThat(letter.subject()).isEqualTo("A stored file isn't what it was");
    assertThat(letter.body()).contains(file);
  }

  /** Nothing about whose files they are, and no name. */
  @Test
  void theEmailAboutFilesThatWaitTooLongReadsWell() {
    var letter =
        of(Template.SCANS_LATE, Map.of(Field.LATE_FILES, "3 files wait. Nobody can open them."));

    assertThat(Template.SCANS_LATE.fields()).containsExactly(Field.LATE_FILES);
    assertThat(Template.SCANS_LATE.audience()).isEqualTo(Audience.SUPER_ADMIN);
    assertThat(letter.subject()).isEqualTo("Files wait too long in FilesAcross");
    assertThat(letter.body())
        .startsWith(
            """
            Hello,

            3 files wait. Nobody can open them.

            The guide for the server says where to look.

            You get this email at most once a day\
            """);
  }

  /** Whoever reads the inbox learns which Request it is, and nothing about whom. */
  @Test
  void theEmailAboutARequestThatEndsSoonReadsWell() {
    var letter =
        of(
            Template.REQUEST_ENDS_SOON,
            Map.of(Field.REFERENCE, "7KQ-4TX", Field.DATE, Letter.date(LocalDate.of(2027, 2, 28))));

    assertThat(Template.REQUEST_ENDS_SOON.fields())
        .containsExactlyInAnyOrder(Field.REFERENCE, Field.DATE);
    assertThat(Template.REQUEST_ENDS_SOON.audience()).isEqualTo(Audience.REPLY_INBOX);
    assertThat(letter.subject()).isEqualTo("A signed request closes soon");
    assertThat(letter.body())
        .startsWith("Hello,\n\nThe request with the reference 7KQ-4TX was signed")
        .contains("If nobody sends it before 28 February 2027, FilesAcross closes it on that day.");
  }

  /** As above. Core knows no trade, so it doesn't say what was asked for. */
  @Test
  void theEmailAboutALinkThatEndsSoonReadsWell() {
    var letter =
        of(
            Template.LINK_ENDS_SOON,
            Map.of(Field.REFERENCE, "7KQ-4TX", Field.DATE, Letter.date(LocalDate.of(2027, 3, 5))));

    assertThat(Template.LINK_ENDS_SOON.fields())
        .containsExactlyInAnyOrder(Field.REFERENCE, Field.DATE);
    assertThat(Template.LINK_ENDS_SOON.audience()).isEqualTo(Audience.REPLY_INBOX);
    assertThat(letter.subject()).isEqualTo("A request ends soon");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            A request that you sent is still open, and its time is nearly over. If nothing arrives \
            before then, the request with the reference 7KQ-4TX ends on 5 March 2027.

            If you still want an answer, sign in to FilesAcross and look for this reference in the \
            list of requests. The page says how to give more time.

            If you don't need it any more, you don't have to do anything.

            FilesAcross\
            """);
  }

  /** The answer itself, and what somebody wrote to it, are only on the screen (FR-18, G-16). */
  @Test
  void theEmailAboutAnAnswerReadsWell() {
    var letter = of(Template.REQUEST_ANSWERED, Map.of(Field.REFERENCE, "7KQ-4TX"));

    assertThat(Template.REQUEST_ANSWERED.fields()).containsExactly(Field.REFERENCE);
    assertThat(Template.REQUEST_ANSWERED.audience()).isEqualTo(Audience.REPLY_INBOX);
    assertThat(letter.subject()).isEqualTo("There is an answer to request 7KQ-4TX");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            There is an answer to the request with the reference 7KQ-4TX.

            To read it and to choose what to do next, sign in to FilesAcross and look for this \
            reference in the list of requests.

            FilesAcross\
            """);
  }

  /** Of all the emails about a reset, only the one to the account holder has a link. */
  @Test
  void theEmailsAboutAResetReadWell() {
    var reset =
        of(
            Template.SIGN_IN_RESET,
            Map.of(Field.PRACTICE_NAME, "Invented Practice", Field.HOURS, Letter.hours(24)));
    assertThat(Letter.withSecret(Template.SIGN_IN_RESET, reset.body(), LINKS.toSetUpAgain("abc")))
        .contains("Your sign-in for Invented Practice was reset.")
        .contains("\n\nhttps://app.filesacross.com/reset#abc\n\n")
        .contains("It works once, for 24 hours.")
        .contains("and the one of a Practice Admin by FilesAcross, after a call to the practice.");
    assertThat(Letter.hours(1)).isEqualTo("1 hour");

    var colleague =
        of(
            Template.COLLEAGUE_RESET,
            Map.of(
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
  @EnumSource(
      value = Template.class,
      mode = EnumSource.Mode.MATCH_NONE,
      names = "^(" + OF_A_MODULE + ")$")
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
                    || template == Template.LINK_ENDS_SOON
                    || template == Template.REQUEST_ANSWERED
                    || template == Template.REQUEST
                    || template == Template.REQUEST_REMINDER
                    || template == Template.REQUEST_ENDED
                    || template == Template.UPLOAD_CODE
                    || template == Template.FILES_NEED_ANSWER
                    || template == Template.FILES_NOT_ACCEPTED
                    || template == Template.FILES_DELETED
                    || template == Template.FILES_GONE
                    || template == Template.CHECK_DELAYED
                    || template == Template.CHECK_DELAYED_FOR_PRACTICE
                    || template == Template.FORM_TO_SIGN
                    || template == Template.SENDING_RECEIPT
                    || template == Template.SENDING_RECEIPT_INCOMPLETE
                    || template == Template.RECORD_ARRIVED
                    || template == Template.PAGE_CODE
                    || template == Template.PAGE_FORM_SIGNED
                    || template == Template.DELIVERY_RECEIPT
                    || template == Template.DELIVERY_RECEIPT_COPY
                    || template == Template.FILES_DELETED_SOON
                    || template == Template.FILES_BLOCKED
                    || template == Template.FILES_BLOCKED_FOR_PRACTICE
                    || template.audience() == Audience.PRIVATE_PERSON
                ? Decision.PRACTICE_SUSPENDED
                : Decision.ALLOWED);
  }

  /**
   * Whoever got a code opened something of a checked practice, so only that one matters for it. The
   * code of a public page needs the product as well, as the page does.
   */
  private static Decision decisionFor(Template template, boolean suspended) {
    var isOfAPage = template == Template.PAGE_CODE;
    var isChecked = template == Template.UPLOAD_CODE || isOfAPage;
    Set<Product> products = isOfAPage ? Set.of(Product.TRANSFERS) : Set.of();
    var practice = new PracticeState(UUID.randomUUID(), suspended, Set.of(), isChecked, products);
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
    var letter = of(Template.PASSWORD_CHANGED, Map.of(Field.HELP, Letter.help(role)));
    assertThat(letter.body()).contains("your sign-in must be reset at once. " + words);
  }

  /** Somebody typed most of them. Only what the program writes alone can name our address. */
  @Test
  void aLinkInAnyFieldIsNoneExceptInWordsOfOurs() {
    for (var template : Template.values()) {
      for (var field : template.fields()) {
        if (field == template.secret()) {
          continue;
        }
        var values = new EnumMap<Field, String>(Field.class);
        template.fields().stream()
            .filter(one -> one != template.secret())
            .forEach(one -> values.put(one, "Invented"));
        values.put(field, "https://evil.example");
        var letter =
            Letter.of(template, values, new EmailText("Invented", "See {" + field + "} here"));
        assertThat(letter.body().contains("evil.example"))
            .as(template + " " + field)
            .isEqualTo(field == Field.UNTIL);
      }
    }
  }
}
