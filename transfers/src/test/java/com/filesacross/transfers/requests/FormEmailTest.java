package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The words of the email that brings a form to sign (AD-9). TemplateTest has the rules for all, and
 * EmailWordsTest checks its fixed sentences.
 */
class FormEmailTest {

  /** Everything that a mail program could make a link of: "http://", "www." or "word.word". */
  private static final Pattern LINK_LIKE = Pattern.compile("\\S*(://|\\w\\.+\\w)\\S*");

  private static Letter letter(String practice) {
    return Wordings.example(
        Template.FORM_TO_SIGN,
        Map.of(
            Field.PRACTICE_NAME,
            practice,
            Field.PHONE,
            FormWords.grouped("0255501199"),
            Field.DATE,
            Letter.date(LocalDate.of(2027, 1, 7))),
        FormEmails.WORDS.text(Template.FORM_TO_SIGN));
  }

  /** It can go to a stranger, so it says neither whom it is about nor what for. */
  @Test
  void itSaysOnlyThis() {
    var letter = letter("Invented Hill Clinic");
    assertThat(letter.subject()).isEqualTo("A form for you to sign, from Invented Hill Clinic");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            Invented Hill Clinic asks you to read and sign a form.

            {FORM_LINK}

            First, the page asks for the date of birth of the person whom the form is about. The \
            link works until 7 January 2027.

            Please never email a copy of an ID to us.

            Not sure this is genuine? Phone us on (02) 5550 1199. If you didn't expect this email, \
            please ignore it.

            Thank you,
            Invented Hill Clinic\
            """);
  }

  /** Nobody has checked anything yet, so it names nobody, no Old Practice and no Reference. */
  @Test
  void theOneAfterAPublicPageSaysOnlyThis() {
    var letter =
        Wordings.example(
            Template.PAGE_FORM_SIGNED,
            Map.of(
                Field.PRACTICE_NAME,
                "Invented Hill Clinic",
                Field.PHONE,
                FormWords.grouped("0255501199")),
            FormEmails.WORDS.text(Template.PAGE_FORM_SIGNED));
    assertThat(letter.subject()).isEqualTo("We have your form, Invented Hill Clinic");
    assertThat(letter.body())
        .isEqualTo(
            """
            Hello,

            We have your form. We will check the details first. Nothing has been sent to your old \
            practice yet.

            Please never email a copy of an ID to us.

            Not sure this is genuine? Phone us on (02) 5550 1199.

            Thank you,
            Invented Hill Clinic\
            """);
  }

  @ParameterizedTest
  @ValueSource(strings = {"https://evil.example/x", "www.evil.example", "a.b@c.d", "{FORM_LINK}"})
  void aNameIsNeverALink(String typed) {
    var letter = letter(typed);
    assertThat(LINK_LIKE.matcher(letter.subject() + " " + letter.body()).results()).isEmpty();
    assertThat(letter.body()).containsOnlyOnce("{FORM_LINK}");
  }

  @ParameterizedTest
  @CsvSource({
    "DELAYED,",
    "DELIVERED,",
    "NOT_TRIED, NOT_TRIED",
    "RETURNED, RETURNED",
    "NO_MAILBOX, NO_MAILBOX",
    "COMPLAINT, COMPLAINT"
  })
  void whatIsReportedIsAProblemOrNot(EmailReports.Kind kind, FormEmailProblem problem) {
    assertThat(FormEmailProblem.of(kind)).isEqualTo(Optional.ofNullable(problem));
  }
}
