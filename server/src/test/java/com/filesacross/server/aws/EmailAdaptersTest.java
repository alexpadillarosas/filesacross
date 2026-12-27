package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.email.EmailRefusedException;
import com.filesacross.core.email.EmailReports.Kind;
import com.filesacross.core.email.EmailReports.Report;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailSender.Sender;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * SES and SQS, with a stand-in for infra/server/bin/email-one. The real one is tried by
 * infra/tests/check-release.sh, with a stand-in for AWS.
 */
class EmailAdaptersTest {

  private static final Email EMAIL =
      new Email(
          "no-reply@filesacross.com",
          "kim@clinic.example",
          "Your \"invitation\"",
          "Hello Zoë\n",
          null);

  private Path folder;
  private ServerSocketChannel server;
  private final List<String> questions = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void listen() throws IOException {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    folder = Files.createTempDirectory(Path.of("/tmp"), "fa-email");
    server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
    server.bind(UnixDomainSocketAddress.of(folder.resolve("s")));
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
    Files.deleteIfExists(folder.resolve("s"));
    Files.delete(folder);
  }

  /** One after the other, each on its own connection. */
  private void answerWith(String... answers) {
    Thread.ofVirtual()
        .start(() -> {
          for (var answer : answers) {
            try (var connection = server.accept()) {
              var reader = Channels.newReader(connection, "US-ASCII");
              var line = new StringBuilder();
              for (var next = reader.read(); next >= 0 && next != '\n'; next = reader.read()) {
                line.append((char) next);
              }
              questions.add(line.toString());
              Channels.newOutputStream(connection).write(answer.getBytes());
            } catch (IOException e) {
              return; // the test then sees that a question is missing
            }
          }
        });
  }

  private HelperSocket service() {
    return SesEmailSender.emailService(folder.resolve("s"), Duration.ofSeconds(2));
  }

  @Test
  void anEmailGoesInOneLineAndItsIdComesBack() {
    answerWith("ok 0108-invented-000000\n");

    assertThat(new SesEmailSender(service()).send(EMAIL)).isEqualTo("0108-invented-000000");

    assertThat(questions).hasSize(1);
    var question = List.of(questions.getFirst().split(" "));
    assertThat(question.getFirst()).isEqualTo("send");
    assertThat(question.subList(1, question.size()))
        .extracting(part -> new String(Base64.getDecoder().decode(part), StandardCharsets.UTF_8))
        .containsExactly("kim@clinic.example", "Your \"invitation\"", "Hello Zoë\n");
  }

  @Test
  void anEmailOfAPracticeAlsoSaysWhoSendsItAndWhereAnswersGo() {
    answerWith("ok 0108-invented-000000\n");
    new SesEmailSender(service())
        .send(
            new Email(
                EMAIL.from(),
                EMAIL.to(),
                EMAIL.subject(),
                EMAIL.text(),
                new Sender("Zoë's Practice, by FilesAcross", "inbox@clinic.example")));

    assertThat(List.of(questions.getFirst().split(" ")).subList(4, 6))
        .extracting(part -> new String(Base64.getDecoder().decode(part), StandardCharsets.UTF_8))
        .containsExactly("Zoë's Practice, by FilesAcross", "inbox@clinic.example");
    assertThat(questions.getFirst().split(" ")).hasSize(6);
  }

  @Test
  void anEmailThatIsNeverAcceptedIsToldApart() {
    answerWith("refused\n");
    assertThatThrownBy(() -> new SesEmailSender(service()).send(EMAIL))
        .isInstanceOf(EmailRefusedException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "failed\n", "refused", "ok \n", "ok 1", "ok 1 2\n"})
  void anyOtherAnswerMeansNotSentAndRepeatsNothing(String answer) {
    answerWith(answer);
    assertThatThrownBy(() -> new SesEmailSender(service()).send(EMAIL))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .hasMessage("The email service could not send");
  }

  @Test
  void reportsAreReadAndOtherKindsRemoved() {
    answerWith(
        """
        Bounce/Permanent/NoEmail id-1 receipt/1=
        Bounce/Permanent/General id-6 receipt/6=
        Bounce/Permanent/OnAccountSuppressionList id-7 receipt/7=
        Bounce/Transient/MailboxFull id-8 receipt/8=
        Complaint id-9 receipt/9=
        Open id-2 receipt/2=
        DeliveryDelay id-3 receipt/3=
        Delivery id-4 receipt/4=
        Reject id-5 receipt/5=
        ok
        """,
        "ok\n",
        "ok\n");
    var reports = new SqsEmailReports(service());

    assertThat(reports.next())
        .containsExactly(
            new Report("id-1", Kind.NO_MAILBOX, "receipt/1="),
            new Report("id-6", Kind.NO_MAILBOX, "receipt/6="),
            new Report("id-7", Kind.RETURNED, "receipt/7="),
            new Report("id-8", Kind.RETURNED, "receipt/8="),
            new Report("id-9", Kind.COMPLAINT, "receipt/9="),
            new Report("id-3", Kind.DELAYED, "receipt/3="),
            new Report("id-4", Kind.DELIVERED, "receipt/4="),
            new Report("id-5", Kind.RETURNED, "receipt/5="));
    reports.remove(new Report("id-1", Kind.RETURNED, "receipt/1="));

    assertThat(questions).containsExactly("next", "done receipt/2=", "done receipt/1=");
  }

  @Test
  void anEmptyQueueGivesNothing() {
    answerWith("ok\n");
    assertThat(new SqsEmailReports(service()).next()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "failed\n", "Bounce id-1 receipt\n", "Bounce id-1\nok\n"})
  void anUnfinishedListIsAFailure(String answer) {
    answerWith(answer);
    assertThatThrownBy(() -> new SqsEmailReports(service()).next())
        .isInstanceOf(TemporarilyUnavailableException.class)
        .hasMessageNotContaining("id-1");
  }
}
