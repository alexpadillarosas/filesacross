package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.email.EmailReports;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads what Amazon SES says about sent emails, from the queue in infra/email.yaml. The queue gets
 * only the kind of event and the message ID, and no address. The same small program as for {@link
 * SesEmailSender} does it:
 *
 * <pre>
 *   next             →   a line "&lt;kind&gt; &lt;message ID&gt; &lt;receipt&gt;" for each report, then "ok"
 *   done &lt;receipt&gt;   →   ok
 * </pre>
 *
 * <p>An email that came back has its reason in the kind, such as "Bounce/Permanent/NoEmail".
 *
 * <p>Tested with the real AWS command and a stand-in for SQS, and not yet with AWS itself.
 */
public class SqsEmailReports implements EmailReports {

  private static final Pattern REPORT = Pattern.compile("(\\S+) (\\S+) (\\S+)");

  private final HelperSocket service;

  public SqsEmailReports(Path socket) {
    this(SesEmailSender.emailService(socket, Duration.ofSeconds(18)));
  }

  SqsEmailReports(HelperSocket service) {
    this.service = service;
  }

  /** Reports of a kind that we didn't ask for are removed here. */
  @Override
  public List<Report> next() {
    var lines = ask("next").lines().toList();
    var reports = new ArrayList<Report>();
    for (var line : lines.subList(0, lines.size() - 1)) {
      var parts = REPORT.matcher(line);
      if (!parts.matches()) {
        throw new TemporarilyUnavailableException("The email service gave an unknown answer");
      }
      var receipt = parts.group(3);
      var kind =
          switch (parts.group(1)) {
            case "Bounce/Permanent/General", "Bounce/Permanent/NoEmail" -> Kind.NO_MAILBOX;
            case "Complaint" -> Kind.COMPLAINT;
            case "DeliveryDelay" -> Kind.DELAYED;
            case "Delivery" -> Kind.DELIVERED;
            case "Reject" -> Kind.RETURNED;
            case String other when other.startsWith("Bounce/") -> Kind.RETURNED;
            default -> null;
          };
      if (kind == null) {
        ask("done " + receipt);
      } else {
        reports.add(new Report(parts.group(2), kind, receipt));
      }
    }
    return reports;
  }

  @Override
  public void remove(Report report) {
    ask("done " + report.receipt());
  }

  private String ask(String question) {
    var answer = service.ask(question);
    if (!answer.equals("ok\n") && !answer.endsWith("\nok\n")) {
      throw new TemporarilyUnavailableException("The email service could not read reports");
    }
    return answer;
  }
}
