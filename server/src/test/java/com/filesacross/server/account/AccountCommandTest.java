package com.filesacross.server.account;

import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.PasskeyHelper;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import jakarta.inject.Inject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What an administrator sees in the terminal. PackagedServerIT runs the real command. */
@ServerTest
class AccountCommandTest {

  private static final Pattern LINK =
      Pattern.compile("  " + Sites.STAFF_ORIGIN + "/set-up#([\\w-]{43})\n");

  @Inject SignInHelper helper;
  @Inject PasskeyHelper passkeys;
  @Inject TestClock clock;

  private String shown;

  @BeforeEach
  void startEmpty() {
    helper.startEmpty();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private boolean run(boolean reset, String typed) throws IOException {
    var terminal = new ByteArrayOutputStream();
    var done =
        new AccountCommand(
                helper.command(),
                Sites.STAFF_ORIGIN,
                new BufferedReader(new StringReader(typed)),
                new PrintStream(terminal, true, StandardCharsets.UTF_8))
            .run(reset);
    shown = terminal.toString(StandardCharsets.UTF_8);
    return done;
  }

  private String token() {
    var link = LINK.matcher(shown);
    assertThat(link.find()).as("a link is shown").isTrue();
    return KnownSecrets.remember(link.group(1));
  }

  @Test
  void createsTheAccountAndShowsTheLink() throws IOException {
    assertThat(run(false, EMAIL + "\n")).isTrue();
    assertThat(shown).contains("It works once, for 30 minutes");
    helper.finishSetUp(token());
  }

  @Test
  void asksAgainWhileTheSetUpIsNotFinished() throws IOException {
    run(false, EMAIL + "\n");
    assertThat(run(false, "other." + EMAIL + "\n")).isTrue();
    assertThat(shown).contains("never finished");
    helper.finishSetUp(token());
    assertThat(helper.asAdministrator("SELECT email FROM core.person"))
        .containsExactly("other." + EMAIL);
    assertThat(helper.history()).filteredOn("EMAIL_CHANGED SERVER_COMMAND"::equals).hasSize(1);
    assertThat(helper.asAdministrator("SELECT h::text FROM core.history h").toString())
        .doesNotContain("clinic");
  }

  @Test
  void theSameAddressAgainIsNoChange() throws IOException {
    run(false, EMAIL + "\n");
    assertThat(run(false, EMAIL + "\n")).isTrue();
    assertThat(helper.history()).doesNotContain("EMAIL_CHANGED SERVER_COMMAND");
  }

  @Test
  void refusesWhenTheAccountIsFinished() throws IOException {
    helper.account();
    var before = helper.asAdministrator("SELECT p::text FROM core.person p");

    assertThat(run(false, EMAIL + "\n")).isFalse();

    assertThat(shown).contains("already set up", "--reset");
    assertThat(LINK.matcher(shown).find()).isFalse();
    assertThat(helper.asAdministrator("SELECT p::text FROM core.person p")).isEqualTo(before);
  }

  @Test
  void resetsWithoutAsking() throws IOException {
    helper.account();
    assertThat(run(true, "")).isTrue();
    helper.finishSetUp(token());
  }

  /** Both devices with a passkey are lost (Story 6.8). */
  @Test
  void aResetOfSomebodyWithPasskeysShowsALinkForTwoNewOnes() throws IOException {
    passkeys.complete();
    assertThat(run(false, EMAIL + "\n")).isFalse();
    assertThat(shown).contains("already set up");

    assertThat(run(true, "")).isTrue();

    assertThat(shown).contains("two new passkeys").doesNotContain("password");
    passkeys.open(token());
  }

  @Test
  void resetsNothingWhenThereIsNoAccount() throws IOException {
    assertThat(run(true, "")).isFalse();
    assertThat(shown).contains("There is no Super Admin yet");
  }

  @Test
  void refusesWhatIsNoAddress() throws IOException {
    for (var typed : new String[] {"", "\n", "invented\n"}) {
      assertThat(run(false, typed)).isFalse();
      assertThat(shown).contains("not an email address");
    }
    assertThat(helper.asAdministrator("SELECT 1 FROM core.person")).isEmpty();
  }
}
