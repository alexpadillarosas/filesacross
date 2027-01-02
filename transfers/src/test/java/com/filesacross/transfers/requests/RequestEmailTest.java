package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.Audience;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.EmailText;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The words of the email to an Old Practice (FR-9, AD-9). TemplateTest has the rules for all. */
class RequestEmailTest {

  private static final String LINK =
      new Links("https://app.filesacross.com", "https://secure.filesacross.com").toUpload("token");

  /** The words of the product requirements. */
  private static final String USB =
      "Please don't post a USB stick. For security reasons we can't use them.";

  /** Everything that a mail program could make a link of: "http://", "www." or "word.word". */
  private static final Pattern LINK_LIKE = Pattern.compile("\\S*(://|\\w\\.+\\w)\\S*");

  private static Letter letter(String practice, boolean isUrgent) {
    return letter(practice, isUrgent, RequestEmails.WORDS.text(Template.REQUEST));
  }

  private static Letter letter(String practice, boolean isUrgent, EmailText text) {
    return letter(practice, isUrgent, true, text);
  }

  private static Letter letter(
      String practice, boolean isUrgent, boolean isUsbRefused, EmailText text) {
    return letter(practice, isUrgent, isUsbRefused, text, "so-far.first");
  }

  private static Letter letter(
      String practice, boolean isUrgent, boolean isUsbRefused, EmailText text, String soFar) {
    var values = new EnumMap<Field, String>(Field.class);
    values.putAll(RequestEmails.values(practice, "0255501199", "7KQ-4TX", isUrgent, isUsbRefused));
    values.put(Field.SO_FAR, RequestEmails.WORDS.line(soFar));
    return Wordings.example(Template.REQUEST, values, text);
  }

  /** As the worker sends it. */
  private static String sent(Letter letter) {
    return letter.body().replace("{" + Field.UPLOAD_LINK + "}", LINK);
  }

  /** Word for word, with the sentence about the fee on a line of its own. */
  @Test
  void itReadsAsAgreed() {
    var letter = letter("Invented Harbour Practice", false);
    assertThat(letter.subject())
        .isEqualTo("Records request from Invented Harbour Practice (ref 7KQ-4TX)");
    assertThat(sent(letter))
        .isEqualTo(
            """
            Hello,

            A patient who has moved to our practice has asked for their records to be sent to us. \
            Their signed request is ready for you to view:

            https://secure.filesacross.com/upload#token

            Please don't post a USB stick. For security reasons we can't use them. You can upload \
            the record with this link. You don't need an account.

            **If you charge a fee, the patient pays it, not us.**

            Please reply to this email with the price and how to pay, and copy in the patient using \
            the contact details on your file.

            Not sure this is genuine? Go to filesacross.com and type 7KQ-4TX, or phone us on \
            (02) 5550 1199. You can check that number on our website.

            Thank you,
            Invented Harbour Practice\
            """);
  }

  /** FR-26: only its first sentence is another one, and it never says what is missing. */
  @Test
  void theOneThatAsksForMoreFilesReadsAsAgreed() {
    var standard = RequestEmails.WORDS.text(Template.REQUEST);
    var first = letter("Invented Harbour Practice", true, true, standard);
    var more = letter("Invented Harbour Practice", true, true, standard, "so-far.more");
    assertThat(more.subject()).isEqualTo(first.subject());
    assertThat(more.body())
        .isEqualTo(
            first
                .body()
                .replace(
                    "A patient who has moved to our practice has asked for their records to be sent"
                        + " to us. Their signed request is ready for you to view:",
                    "We need more files for our signed request for a patient's records. What we need"
                        + " is on the page behind this link:"))
        .isNotEqualTo(first.body());
    assertOnlyOurs(more, "Invented Harbour Practice");
  }

  /** USB_OFF: a practice that takes them has no word about them in it. */
  @Test
  void theSentenceAboutUsbSticksCanBeLeftOut() {
    var standard = RequestEmails.WORDS.text(Template.REQUEST);
    var with = letter("Invented Harbour Practice", false, true, standard).body();
    var without = letter("Invented Harbour Practice", false, false, standard).body();
    assertThat(without)
        .isEqualTo(with.replace(USB + " ", ""))
        .contains("\n\nYou can upload the record with this link. You don't need an account.\n\n")
        .doesNotContainIgnoringCase("USB");
    assertThat(new RequestEmails(null, null, null, null, null).wordsOf(Field.USB))
        .isEqualTo(USB + " ");
  }

  @Test
  void anUrgentOneSaysSoFirst() {
    var letter = letter("Invented Harbour Practice", true);
    assertThat(letter.subject()).startsWith("Urgent: Records request from ");
    assertThat(letter.body()).startsWith("Hello,\n\nUrgent: A patient who has moved");
    assertThat(letter("A", false).subject() + letter("A", false).body()).doesNotContain("rgent");
  }

  /** What waits in the outbox names the link, and never holds it. */
  @Test
  void theWaitingEmailHasNoLink() {
    var letter = letter("Invented Harbour Practice", false);
    assertThat(letter.body()).containsOnlyOnce("{" + Field.UPLOAD_LINK + "}");
    assertThat(letter.subject()).doesNotContain("{");
  }

  /** Whatever a practice calls itself, there is only our link, and only our bold words. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://evil.example/x",
        "www.evil.example",
        "{UPLOAD_LINK}",
        "a.b@c.d",
        "**Pay to account 1**",
        "*{}*Pay to account 1*{}*",
        "evil\u3002example",
        "evil\uFF0Eexample",
        "https\uFF1A\uFF0F\uFF0Fevil"
      })
  void whatWasTypedIsNeverALinkOrBold(String typed) {
    for (var letter : List.of(letter(typed, true), reminder(typed, true, "so-far.sent"))) {
      assertOnlyOurs(letter, typed);
    }
  }

  private static void assertOnlyOurs(Letter letter, String typed) {
    var all = letter.subject() + "\n" + sent(letter) + "\n" + RequestEmails.senderOf(typed);
    // As a mail program may read it, with every wide or foreign dot as a plain one.
    var read = Normalizer.normalize(all, Normalizer.Form.NFKC).replace('\u3002', '.');
    assertThat(LINK_LIKE.matcher(read).results().map(found -> found.group()))
        .containsExactly(LINK, "filesacross.com");
    assertThat(all.split("\\*\\*", -1)).hasSize(3);
  }

  @Test
  void whatWasTypedIsNeverAnEncodedWord() {
    var typed = "=?UTF-8?B?SW52ZW50ZWQ=?=";
    assertThat(letter(typed, false).subject() + RequestEmails.senderOf(typed))
        .contains("= ?UTF-8?B?SW52ZW50ZWQ= ?=")
        .doesNotContain("=?");
  }

  /** Whatever the Super Admin writes, an Old Practice reads this (FR-9). */
  @Test
  void theSentencesOnTheFeeAndTheCheckStay() {
    var standard = RequestEmails.WORDS.text(Template.REQUEST);
    for (var sentence :
        List.of(
            "**If you charge a fee, the patient pays it, not us.**",
            "Not sure this is genuine? Go to filesacross.com and type {REFERENCE}, or phone us on"
                + " {PHONE}. You can check that number on our website.")) {
      assertThat(standard.body()).contains(sentence);
      assertThat(RequestEmails.WORDS.lines()).containsValue(sentence);
    }
  }

  /** Q-12: there is no field that says whom it is about. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {"REQUEST", "REQUEST_REMINDER"})
  void noFieldSaysWhomItIsAbout(Template template) {
    var fields =
        EnumSet.of(
            Field.PRACTICE_NAME,
            Field.PHONE,
            Field.REFERENCE,
            Field.URGENT,
            Field.USB,
            Field.SO_FAR,
            Field.UPLOAD_LINK);
    assertThat(template.fields()).isEqualTo(fields);
  }

  // The email that reminds of a Request

  private static Letter reminder(String practice, boolean isUrgent, String soFar) {
    return reminder(practice, isUrgent, true, soFar);
  }

  private static Letter reminder(
      String practice, boolean isUrgent, boolean isUsbRefused, String soFar) {
    var values = new EnumMap<Field, String>(Field.class);
    values.putAll(RequestEmails.values(practice, "0255501199", "7KQ-4TX", isUrgent, isUsbRefused));
    values.put(Field.SO_FAR, RequestEmails.WORDS.line(soFar));
    return Wordings.example(
        Template.REQUEST_REMINDER, values, RequestEmails.WORDS.text(Template.REQUEST_REMINDER));
  }

  /** Word for word, and the same around each sentence. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "so-far.sent | We sent you a signed request for a patient's records, and it hasn't been"
            + " opened yet. The patient has moved to our practice and asked for their records to be"
            + " sent to us.",
        "so-far.opened | You have opened our signed request for a patient's records. You can upload"
            + " the record with this link, and you can wait until any fee is paid.",
        "so-far.returned | You sent files for our signed request for a patient's records, but we"
            + " don't have them. The page behind this link shows you why. Please send them again.",
        "so-far.taken-back | You sent files for our signed request for a patient's records and then"
            + " took them back, so we don't have them. Please send us the record with this link.",
        "so-far.asked | You asked us to remind you of our signed request for a patient's records. You"
            + " can upload the record with this link, and you can wait until any fee is paid.",
        "so-far.more-sent | We asked you for more files for our signed request for a patient's"
            + " records, and our message hasn't been opened yet. What we need is on the page behind"
            + " this link.",
        "so-far.more-opened | You have opened our message about more files for a patient's records."
            + " You can upload them with this link.",
        "so-far.more-asked | You asked us to remind you that we need more files for a patient's"
            + " records. You can upload them with this link.",
        "so-far.more-returned | You sent more files for a patient's records, but we don't have them."
            + " The page behind this link shows you why. Please send those files again.",
        "so-far.more-taken-back | You sent more files for a patient's records and then took them"
            + " back, so we don't have them. What we need is on the page behind this link."
      },
      quoteCharacter = '`')
  void theReminderReadsAsAgreed(String soFar, String sentence) {
    var letter = reminder("Invented Harbour Practice", false, soFar);
    assertThat(letter.subject())
        .isEqualTo("Reminder: records request from Invented Harbour Practice (ref 7KQ-4TX)");
    assertThat(sent(letter))
        .isEqualTo(
            """
            Hello,

            %s

            https://secure.filesacross.com/upload#token
            This is the same link as before. You don't need an account.

            Please don't post a USB stick. For security reasons we can't use them.

            **If you charge a fee, the patient pays it, not us.**

            If something is stopping you, phone us on (02) 5550 1199.

            Not sure this is genuine? Go to filesacross.com and type 7KQ-4TX, or phone us on \
            (02) 5550 1199. You can check that number on our website.

            Thank you,
            Invented Harbour Practice\
            """
                .formatted(sentence));
    var urgent = reminder("Invented Harbour Practice", true, soFar);
    assertThat(urgent.subject()).isEqualTo("Urgent: " + letter.subject());
    assertThat(urgent.body()).isEqualTo(letter.body().replace("Hello,\n\n", "Hello,\n\nUrgent: "));
  }

  /** Only a page on which somebody can do so is spoken of, so it is a sentence of its own. */
  @Test
  void theReminderSaysHowToGetMoreTime() {
    assertThat(RequestEmails.WORDS.line("so-far.more-time"))
        .isEqualTo("If you need more time, open the link and choose \"Remind me on\".");
  }

  /** USB_OFF: the paragraph goes with its sentence, and leaves no gap. */
  @Test
  void theReminderCanLeaveOutTheSentenceAboutUsbSticks() {
    var with = reminder("Invented Harbour Practice", false, true, "so-far.sent").body();
    var without = reminder("Invented Harbour Practice", false, false, "so-far.sent").body();
    assertThat(without)
        .isEqualTo(with.replace(USB + "\n\n", ""))
        .contains("You don't need an account.\n\n**If you charge")
        .doesNotContainIgnoringCase("USB");
  }

  // The email that says that a Request has ended

  private static Letter ended(String practice) {
    var values =
        Map.of(
            Field.PRACTICE_NAME,
            practice,
            Field.PHONE,
            "(02) 5550 1199",
            Field.REFERENCE,
            "7KQ-4TX");
    return Wordings.example(
        Template.REQUEST_ENDED, values, RequestEmails.WORDS.text(Template.REQUEST_ENDED));
  }

  /** Word for word. It says neither why nor whom it was about, and it has no link. */
  @Test
  void theEmailAboutTheEndReadsAsAgreed() {
    var letter = ended("Invented Harbour Practice");
    assertThat(letter.subject())
        .isEqualTo("Records request 7KQ-4TX from Invented Harbour Practice has ended");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            Our records request with the reference 7KQ-4TX has ended. Please don't send anything \
            for it. The link that we emailed you for it doesn't work any more.

            If something is already on its way to us, please phone us on (02) 5550 1199.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number on \
            our website.

            Thank you,
            Invented Harbour Practice\
            """);
    assertThat(letter.subject() + letter.body())
        .doesNotContainIgnoringCase("patient")
        .doesNotContainIgnoringCase("withdr")
        .doesNotContainIgnoringCase("urgent")
        .doesNotContain("{");
    assertThat(Template.REQUEST_ENDED.fields())
        .containsExactlyInAnyOrder(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE);
  }

  @ParameterizedTest
  @ValueSource(strings = {"https://evil.example/x", "www.evil.example", "**Pay to account 1**"})
  void theEmailAboutTheEndHasNoLinkAndNothingBold(String typed) {
    var letter = ended(typed);
    assertThat(letter.subject() + "\n" + letter.body())
        .doesNotContainPattern(LINK_LIKE)
        .doesNotContain("**");
  }

  @Test
  void theSentencesAboutTheEndStay() {
    var standard = RequestEmails.WORDS.text(Template.REQUEST_ENDED);
    for (var sentence :
        List.of(
            "Please don't send anything for it.",
            "Not sure this is genuine? Phone us on {PHONE}. You can check that number on our"
                + " website.")) {
      assertThat(standard.body()).contains(sentence);
      assertThat(RequestEmails.WORDS.lines()).containsValue(sentence);
    }
  }

  // When the record arrived another way

  private static Letter arrived(String practice, String unused) {
    return Wordings.example(
        Template.REQUEST_ARRIVED,
        Map.of(
            Field.PRACTICE_NAME,
            practice,
            Field.PHONE,
            "(02) 5550 1199",
            Field.REFERENCE,
            "7KQ-4TX",
            Field.UNUSED_FILES,
            unused),
        RequestEmails.WORDS.text(Template.REQUEST_ARRIVED));
  }

  private static String unusedFiles() {
    return new EndNotices(null, null, null, null).wordsOf(Field.UNUSED_FILES);
  }

  /** Word for word. It says neither how it arrived nor whom it is about, and it has no link. */
  @Test
  void theEmailThatNothingMoreIsNeededReadsAsAgreed() {
    var letter = arrived("Invented Harbour Practice", "");
    assertThat(letter.subject())
        .isEqualTo(
            "Records request 7KQ-4TX from Invented Harbour Practice: nothing more is needed");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            We have the records for our request with the reference 7KQ-4TX now. Nothing more is \
            needed. The link that we emailed you for it doesn't work any more.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number on \
            our website.

            Thank you,
            Invented Harbour Practice\
            """);
    assertThat(letter.subject() + letter.body())
        .doesNotContainIgnoringCase("patient")
        .doesNotContainIgnoringCase("usb")
        .doesNotContainIgnoringCase("paper")
        .doesNotContainIgnoringCase("messaging")
        .doesNotContain("{");
    assertThat(Template.REQUEST_ARRIVED.fields())
        .containsExactlyInAnyOrder(
            Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE, Field.UNUSED_FILES);
  }

  /** Only then, and the program says it, so no wording can leave it out. */
  @Test
  void whoseFilesWereBeingCheckedReadsThatTheyAreNotUsed() {
    assertThat(unusedFiles())
        .isEqualTo(
            "Files that you sent with the link weren't used and are deleted. You don't need to send"
                + " them again.");
    assertThat(arrived("Invented Harbour Practice", unusedFiles()).body())
        .isEqualTo(
            arrived("Invented Harbour Practice", "")
                .body()
                .replace("\n\nNot sure this", "\n\n" + unusedFiles() + "\n\nNot sure this"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"https://evil.example/x", "www.evil.example", "**Pay to account 1**"})
  void theEmailThatNothingMoreIsNeededHasNoLinkAndNothingBold(String typed) {
    var letter = arrived(typed, unusedFiles());
    assertThat(letter.subject() + "\n" + letter.body())
        .doesNotContainPattern(LINK_LIKE)
        .doesNotContain("**");
  }

  @Test
  void theSentencesAboutTheArrivalStay() {
    var standard = RequestEmails.WORDS.text(Template.REQUEST_ARRIVED);
    for (var sentence :
        List.of(
            "Nothing more is needed.",
            "Not sure this is genuine? Phone us on {PHONE}. You can check that number on our"
                + " website.")) {
      assertThat(standard.body()).contains(sentence);
      assertThat(RequestEmails.WORDS.lines()).containsValue(sentence);
    }
  }

  // The emails about files that were sent

  private static Letter aboutFiles(Template template, String practice) {
    return aboutFiles(template, practice, "");
  }

  /**
   * @param before that files which arrived before aren't affected, or nothing
   */
  private static Letter aboutFiles(Template template, String practice, String before) {
    var reference =
        template.fields().contains(Field.DATE)
            ? Map.of(Field.REFERENCE, "7KQ-4TX", Field.DATE, "4 February 2027")
            : Map.of(Field.REFERENCE, "7KQ-4TX");
    var values =
        template.fields().contains(Field.PHONE)
            ? Map.of(
                Field.PRACTICE_NAME,
                practice,
                Field.PHONE,
                "(02) 5550 1199",
                Field.REFERENCE,
                "7KQ-4TX")
            : reference;
    var all = new EnumMap<Field, String>(values);
    if (template.fields().contains(Field.ARRIVED_BEFORE)) {
      all.put(Field.ARRIVED_BEFORE, before);
    }
    return Wordings.example(template, all, RequestEmails.WORDS.text(template));
  }

  /** Whoever added a missing file must not think that the rest is gone, too. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {"FILES_DELETED", "FILES_GONE"})
  void aboutFilesThatWereAddedLaterTheEmailSaysThatTheOthersAreThere(Template template) {
    var practice = "Invented Harbour Practice";
    var before = RequestEmails.arrivedBefore();
    assertThat(before)
        .isEqualTo(
            "This is only about files that you added later. The files that we received before"
                + " aren't affected.");
    var body = aboutFiles(template, practice, before).body();
    assertThat(body).contains("\n\n" + before + "\n\n");
    assertThat(body.replace(before + "\n\n", "")).isEqualTo(aboutFiles(template, practice).body());
  }

  @Test
  void theQuestionAboutFilesReadsAsAgreed() {
    var letter = aboutFiles(Template.FILES_NEED_ANSWER, "Invented Harbour Practice");
    assertThat(letter.subject())
        .isEqualTo("Records request 7KQ-4TX: please answer a question about your files");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            You sent files for our records request with the reference 7KQ-4TX, and we \
            need your answer about some of them. The page shows you which ones, and what to \
            choose.

            Use the link in our earlier email, or go to secure.filesacross.com and type the \
            reference.

            Until you answer, we don't get any of the files. If nobody answers in time, all \
            of them are deleted.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number \
            on our website.

            Thank you,
            Invented Harbour Practice\
            """);
  }

  @Test
  void theEmailThatNoneWasAcceptedReadsAsAgreed() {
    var letter = aboutFiles(Template.FILES_NOT_ACCEPTED, "Invented Harbour Practice");
    assertThat(letter.subject())
        .isEqualTo("Records request 7KQ-4TX: we couldn't accept your files");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            We couldn't accept the files that you sent for our records request with the \
            reference 7KQ-4TX. They were deleted, so please add them again. The page shows \
            you why.

            Use the link in our earlier email, or go to secure.filesacross.com and type the \
            reference.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number \
            on our website.

            Thank you,
            Invented Harbour Practice\
            """);
  }

  @Test
  void theEmailThatFilesWereDeletedReadsAsAgreed() {
    var letter = aboutFiles(Template.FILES_DELETED, "Invented Harbour Practice");
    assertThat(letter.subject()).isEqualTo("Records request 7KQ-4TX: please send your files again");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            The files that you sent for our records request with the reference 7KQ-4TX \
            didn't reach us, and they were deleted. Please add them again. The page shows \
            you why.

            Use the link in our earlier email, or go to secure.filesacross.com and type the \
            reference.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number \
            on our website.

            Thank you,
            Invented Harbour Practice\
            """);
  }

  /** The link doesn't open any more, so it isn't named. */
  @Test
  void theEmailThatFilesAreGoneReadsAsAgreed() {
    var letter = aboutFiles(Template.FILES_GONE, "Invented Harbour Practice");
    assertThat(letter.subject()).isEqualTo("Records request 7KQ-4TX: your files didn't reach us");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            The files that you sent for our records request with the reference 7KQ-4TX \
            didn't reach us, and they were deleted. The time for this request is over, so \
            you can't add them again.

            If you still want to send them, please phone us on (02) 5550 1199.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number \
            on our website.

            Thank you,
            Invented Harbour Practice\
            """);
    assertThat(letter.body()).doesNotContainIgnoringCase("link").doesNotContain("secure.");
  }

  @Test
  void theEmailAboutALongCheckReadsAsAgreed() {
    var letter = aboutFiles(Template.CHECK_DELAYED, "Invented Harbour Practice");
    assertThat(letter.subject())
        .isEqualTo("Records request 7KQ-4TX: the check of your files is taking longer");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            The files that you sent for our records request with the reference 7KQ-4TX are \
            still being checked. That is taking longer than usual. You don't need to do \
            anything now. You will get another email if you are needed.

            To see how it is going, use the link in our earlier email, or go to \
            secure.filesacross.com and type the reference.

            Not sure this is genuine? Phone us on (02) 5550 1199. You can check that number \
            on our website.

            Thank you,
            Invented Harbour Practice\
            """);
  }

  @Test
  void theOneForThePracticeReadsAsAgreed() {
    var letter = aboutFiles(Template.CHECK_DELAYED_FOR_PRACTICE, "Invented Harbour Practice");
    assertThat(letter.subject())
        .isEqualTo("The check of the files for request 7KQ-4TX is taking longer");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            The old practice sent files for the request with the reference 7KQ-4TX. They are \
            still being checked for viruses and unsafe contents, and that is taking longer \
            than usual. You don't need to do anything. The check goes on by itself.

            To see the request, sign in to FilesAcross.

            FilesAcross\
            """);
  }

  @Test
  void theOneThatFilesHaveArrivedReadsAsAgreed() {
    var letter = aboutFiles(Template.RECORD_ARRIVED, "Invented Harbour Practice");
    assertThat(letter.subject()).isEqualTo("Files for 7KQ-4TX have arrived");
    assertThat(letter.body())
        .isEqualTo(
            """
            The files for your request 7KQ-4TX are here. Sign in to FilesAcross and open the \
            request to download them.

            Check every file before you add it to a record. We delete these files on 4 February \
            2027, or as soon as somebody has confirmed them.\
            """);
    assertThat(Template.RECORD_ARRIVED.fields())
        .containsExactlyInAnyOrder(Field.REFERENCE, Field.DATE);
    assertThat(Template.RECORD_ARRIVED.audience()).isEqualTo(Audience.REPLY_INBOX);
  }

  /** None says whom it is about, which file, how many or what was found, and none has a link. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {
        "FILES_NEED_ANSWER",
        "FILES_NOT_ACCEPTED",
        "FILES_DELETED",
        "FILES_GONE",
        "CHECK_DELAYED",
        "CHECK_DELAYED_FOR_PRACTICE",
        "RECORD_ARRIVED",
        "FILES_DELETED_SOON"
      })
  void theEmailsAboutFilesSayNothingOfThem(Template template) {
    for (var typed :
        List.of("https://evil.example/x", "www.evil.example", "**Pay to account 1**")) {
      var letter = aboutFiles(template, typed);
      var all = letter.subject() + "\n" + letter.body();
      assertThat(LINK_LIKE.matcher(all).results().map(found -> found.group()))
          .allMatch("secure.filesacross.com"::equals);
      assertThat(all)
          .doesNotContain("**", "{", "#")
          .doesNotContainIgnoringCase("patient")
          .doesNotContainIgnoringCase("password")
          .doesNotContainIgnoringCase("virus was");
    }
    var fields = template.fields();
    assertThat(fields).contains(Field.REFERENCE);
    assertThat(
            List.of(
                Field.PRACTICE_NAME,
                Field.PHONE,
                Field.REFERENCE,
                Field.DATE,
                // A sentence of ours about all files together, or nothing.
                Field.ARRIVED_BEFORE))
        .containsAll(fields);
    assertThat(fields.contains(Field.DATE))
        .isEqualTo(template == Template.RECORD_ARRIVED || template == Template.FILES_DELETED_SOON);
    var standard = RequestEmails.WORDS.text(template);
    var lines = RequestEmails.WORDS.lines();
    var kept =
        lines.stringPropertyNames().stream()
            .filter(key -> key.startsWith(template + ".keep."))
            .map(lines::getProperty)
            .toList();
    assertThat(kept).isNotEmpty().allMatch(standard.body()::contains);
  }

  @Test
  void theWarningBeforeFilesAreDeletedReadsAsAgreed() {
    var letter = aboutFiles(Template.FILES_DELETED_SOON, "Invented Harbour Practice");
    assertThat(letter.subject()).isEqualTo("Files for 7KQ-4TX will be deleted on 4 February 2027");
    assertThat(letter.body())
        .isEqualTo(
            """
            The files for your request 7KQ-4TX are still in FilesAcross. We delete them for good \
            on 4 February 2027. Sign in to FilesAcross to download and check them before then.\
            """);
    assertThat(Template.FILES_DELETED_SOON.audience()).isEqualTo(Audience.REPLY_INBOX);
  }

  private static Letter confirmed(Template template, String practice) {
    return confirmed(template, practice, "");
  }

  private static Letter confirmed(Template template, String practice, String blocked) {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.PRACTICE_NAME, practice);
    values.put(Field.REFERENCE, "7KQ-4TX");
    values.put(Field.CONFIRMED_AT, "5 January 2027, 10:07 am Australian Eastern Daylight Time");
    values.put(Field.NUMBER_OF_FILES, "3");
    values.put(Field.BLOCKED_FILES, blocked);
    // The practice's own copy doesn't name it.
    values.keySet().retainAll(template.fields());
    return Wordings.example(template, values, RequestEmails.WORDS.text(template));
  }

  /** So that a smaller number than in the first receipt isn't a riddle. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {"DELIVERY_RECEIPT", "DELIVERY_RECEIPT_COPY"})
  void bothReceiptsSayWhatWasBlocked(Template template) {
    assertThat(new DeliveryReceipts(null, null).wordsOf(Field.BLOCKED_FILES))
        .isEqualTo(
            "2 more files were blocked because of a virus. Nobody confirmed them, and they are"
                + " deleted too.");
    var body =
        confirmed(
                template,
                "Invented Harbour Practice",
                new DeliveryReceipts(null, null).wordsOf(Field.BLOCKED_FILES))
            .body();
    assertThat(body)
        .contains(
            "Files confirmed now: 3.",
            "Time.\n\n2 more files were blocked because of a virus. Nobody confirmed them, and they"
                + " are deleted too.\n\nFilesAcross is deleting");
  }

  @Test
  void theReceiptsAfterAConfirmationReadAsAgreed() {
    var sender = confirmed(Template.DELIVERY_RECEIPT, "Invented Harbour Practice");
    assertThat(sender.subject()).isEqualTo("Receipt for 7KQ-4TX: files confirmed");
    assertThat(sender.body())
        .isEqualTo(
            """
            Invented Harbour Practice has confirmed that the files for the request 7KQ-4TX \
            belong to the right patient. Files confirmed now: 3. Confirmed on 5 January 2027, \
            10:07 am Australian Eastern Daylight Time.

            FilesAcross is deleting its copies now. Keep this email as your receipt. You don't \
            need to do anything.\
            """);
    var copy = confirmed(Template.DELIVERY_RECEIPT_COPY, "Invented Harbour Practice");
    assertThat(copy.subject()).isEqualTo(sender.subject());
    assertThat(copy.body())
        .isEqualTo(
            """
            You confirmed that the files for the request 7KQ-4TX belong to the right patient. \
            Files confirmed now: 3. Confirmed on 5 January 2027, 10:07 am Australian Eastern \
            Daylight Time.

            FilesAcross is deleting its copies now. The signed form, the receipts and the history \
            stay in FilesAcross. Keep this email as your receipt. You don't need to do anything.\
            """);
    assertThat(Template.DELIVERY_RECEIPT_COPY.audience()).isEqualTo(Audience.REPLY_INBOX);
  }

  /** Neither has a link, and no typed name can make one. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {"DELIVERY_RECEIPT", "DELIVERY_RECEIPT_COPY"})
  void theReceiptsAfterAConfirmationHaveNoLink(Template template) {
    for (var typed :
        List.of("https://evil.example/x", "www.evil.example", "**Pay to account 1**")) {
      var letter = confirmed(template, typed);
      var all = letter.subject() + "\n" + letter.body();
      assertThat(LINK_LIKE.matcher(all).find()).isFalse();
      assertThat(all).doesNotContain("**", "{", "#");
    }
  }

  /** What the program says of a missing file that can be added. */
  private static final String STILL_OPEN =
      new Receipts(null, null, null, null).wordsOf(Field.UNTIL);

  private static Letter receipt(Template template, String practice, String business) {
    return receipt(template, practice, business, STILL_OPEN);
  }

  private static Letter receipt(Template template, String practice, String business, String until) {
    var values =
        new EnumMap<Field, String>(
            Map.of(
                Field.BUSINESS_NAME,
                business,
                Field.PRACTICE_NAME,
                practice,
                Field.PHONE,
                "(02) 5550 1199",
                Field.REFERENCE,
                "7KQ-4TX",
                Field.SENT_AT,
                "5 January 2027, 10:07 am Australian Eastern Daylight Time",
                Field.NUMBER_OF_FILES,
                "3"));
    if (template.fields().contains(Field.UNTIL)) {
      values.put(Field.UNTIL, until);
    }
    return Wordings.example(template, values, RequestEmails.WORDS.text(template));
  }

  @Test
  void theReceiptReadsAsAgreed() {
    var whole =
        receipt(Template.SENDING_RECEIPT, "Invented Harbour Practice", "Invented Hill Clinic");
    assertThat(whole.subject()).isEqualTo("Receipt for 7KQ-4TX");
    assertThat(whole.body())
        .isEqualTo(
            """
            Invented Hill Clinic sent files to Invented Harbour Practice for the request \
            7KQ-4TX on 5 January 2027, 10:07 am Australian Eastern Daylight Time. Invented Harbour Practice has \
            received them.

            Files: 3

            Keep this email as your receipt. You don't need to do anything. Questions? Phone \
            Invented Harbour Practice: (02) 5550 1199.\
            """);
    var left =
        "Files: 3\n\nAt least one file was left out. Invented Harbour Practice knows this.\n\n";
    assertThat(STILL_OPEN)
        .isEqualTo(
            """
            You can still add it until the end of 28 February 2027. Open the link in the email \
            that asked for these records.

            Can't find that email? Go to secure.filesacross.com and type 7KQ-4TX.

            Nothing else to add? Then you don't need to do anything.\
            """);
    for (var until : List.of(STILL_OPEN, RequestEmails.WORDS.line("nothing-to-do"))) {
      var incomplete =
          receipt(
              Template.SENDING_RECEIPT_INCOMPLETE,
              "Invented Harbour Practice",
              "Invented Hill Clinic",
              until);
      assertThat(incomplete.subject()).isEqualTo(whole.subject());
      assertThat(incomplete.body())
          .isEqualTo(
              whole
                  .body()
                  .replace("Files: 3\n\n", left + until + "\n\n")
                  .replace("your receipt. You don't need to do anything.", "your receipt."));
    }
    assertThat(RequestEmails.WORDS.line("nothing-to-do"))
        .isEqualTo("You don't need to do anything.");
  }

  /** It has no link at all, sells nothing, and asks for nothing. */
  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {"SENDING_RECEIPT", "SENDING_RECEIPT_INCOMPLETE"})
  void theReceiptHasNoLinkAndSellsNothing(Template template) {
    for (var typed :
        List.of("https://evil.example/x", "www.evil.example", "**Pay to account 1**")) {
      var letter = receipt(template, typed, typed);
      // Only our own sentence says where to type the reference, and what follows is the same.
      var all = (letter.subject() + "\n" + letter.body()).replace(STILL_OPEN, "");
      assertThat(LINK_LIKE.matcher(all).find()).isFalse();
      assertThat(all)
          .doesNotContain("**", "{", "#")
          .doesNotContainIgnoringCase("FilesAcross")
          .doesNotContainIgnoringCase("free")
          .doesNotContainIgnoringCase("try ")
          .doesNotContainIgnoringCase("patient");
    }
  }

  /** What the page says about it: "emailed" only when the provider had it and it didn't return. */
  @ParameterizedTest
  @EnumSource(EmailState.class)
  void whatBecameOfItIsOneOfThree(EmailState state) {
    assertThat(EndNotices.toldOf(state))
        .isEqualTo(
            switch (state) {
              case NOT_SENT, TRYING_AGAIN -> EndNotices.Told.WAITING;
              case SENT, DELIVERED, DELAYED, COMPLAINT -> EndNotices.Told.EMAILED;
              case NOT_TRIED, RETURNED, NO_MAILBOX, FAILED -> EndNotices.Told.NOT_TOLD;
            });
  }

  /** A whole word at the end is worth less than most of the name. */
  @Test
  void aLongNameWithOneSpaceKeepsMostOfIt() {
    assertThat(RequestEmails.senderOf("A " + "b".repeat(150)))
        .isEqualTo("A " + "b".repeat(98) + ", by FilesAcross");
    assertThat(RequestEmails.senderOf("a".repeat(60) + " " + "b".repeat(90)))
        .isEqualTo("a".repeat(60) + ", by FilesAcross");
  }

  /** That it comes through us is never cut off. */
  @Test
  void theSenderIsThePracticeAndUs() {
    assertThat(RequestEmails.senderOf("Invented Harbour Practice"))
        .isEqualTo("Invented Harbour Practice, by FilesAcross");
    for (var name :
        List.of(
            "Practice ".repeat(22).strip(),
            "a".repeat(200),
            "\u4F60".repeat(200),
            "a" + "\uD83D\uDC4B".repeat(199))) {
      var sender = RequestEmails.senderOf(name);
      assertThat(sender).endsWith(", by FilesAcross").doesNotContain("\uFFFD", " ,");
      var kept = sender.substring(0, sender.length() - ", by FilesAcross".length());
      assertThat(name).startsWith(kept);
      assertThat(kept.getBytes(StandardCharsets.UTF_8).length).isBetween(90, 100);
      assertThat(Character.isHighSurrogate(kept.charAt(kept.length() - 1))).isFalse();
    }
  }
}
