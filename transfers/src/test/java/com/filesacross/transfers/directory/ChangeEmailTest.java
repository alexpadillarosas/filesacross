package com.filesacross.transfers.directory;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The words of the emails about another address (AD-9). TemplateTest has the rules for all, and
 * EmailWordsTest checks that each has its fixed sentence.
 */
class ChangeEmailTest {

  private static final Letter.Words WORDS = new ChangeEmails(null, null).words();

  /** Everything that a mail program could make a link of: "http://", "www." or "word.word". */
  private static final Pattern LINK_LIKE = Pattern.compile("\\S*(://|\\w\\.+\\w)\\S*");

  private static Letter letter(Template template, String business) {
    var values =
        template.fields().isEmpty()
            ? Map.<Field, String>of()
            : Map.of(Field.BUSINESS_NAME, business);
    return Wordings.example(template, values, WORDS.text(template));
  }

  @ParameterizedTest
  @EnumSource(
      value = Template.class,
      names = {"CHANGE_WAITS", "CHANGE_WAITS_FOR_SUPER_ADMIN", "ADDRESS_REPLACED"})
  void theStandardWordsFollowOurOwnRules(Template template) {
    var letter = letter(template, "Invented Hill Clinic");
    assertThat(letter.subject()).isNotBlank().doesNotContain("{", "Invented");
    assertThat(letter.body()).doesNotContain("{");
    assertThat(LINK_LIKE.matcher(letter.body()).results()).isEmpty();
  }

  /** The people of the practice find both addresses on the screen, where only they can see them. */
  @Test
  void theRemindersNameNobody() {
    for (var template : List.of(Template.CHANGE_WAITS, Template.CHANGE_WAITS_FOR_SUPER_ADMIN)) {
      assertThat(template.fields()).isEmpty();
      assertThat(letter(template, "").body())
          .contains("on hold")
          .contains("If nobody decides in time, the old address stays.");
    }
  }

  /** The mailbox can belong to somebody else by now, so it says neither who asked nor what for. */
  @Test
  void theOldAddressIsToldWithoutTheNewOne() {
    assertThat(Template.ADDRESS_REPLACED.fields()).containsExactly(Field.BUSINESS_NAME);
    assertThat(letter(Template.ADDRESS_REPLACED, "Invented Hill Clinic").body())
        .isEqualTo(
            """
            Hello,

            Until now, medical practices used this address to ask Invented Hill Clinic for records \
            through FilesAcross. Somebody told us that it has another address now, so requests \
            don't come here any more.

            Links and codes in earlier emails to this address don't work any more.

            Is this still the right address of Invented Hill Clinic? Then please phone the practice \
            that sent you a request, and tell them.

            FilesAcross\
            """);
  }

  /** Anybody can type a name into the list. */
  @ParameterizedTest
  @ValueSource(strings = {"https://evil.example/x", "www.evil.example", "a.b@c.d", "{LINK}"})
  void aNameIsNeverALink(String typed) {
    var letter = letter(Template.ADDRESS_REPLACED, typed);
    assertThat(LINK_LIKE.matcher(letter.body()).results()).isEmpty();
  }
}
