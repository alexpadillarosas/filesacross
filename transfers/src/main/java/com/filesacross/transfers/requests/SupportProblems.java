package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Requests of every practice in which something of the system is stuck (G-38). It is asked anew
 * each time and stored nowhere, so what is solved is gone. What waits for people of a practice is
 * in {@link TaskReasons}. The times are those of the alerts, so both say the same.
 */
@ApplicationScoped
public class SupportProblems {

  /** More than anybody reads, and then something bigger is wrong. */
  private static final int SHOWN = 200;

  /** An email leaves within seconds after "Send". */
  private static final Duration SENDING_LATE = Duration.ofHours(1);

  /** The provider of the emails is asked again within minutes, and then within hours. */
  private static final Duration TRYING_LATE = Duration.ofHours(1);

  /**
   * Nothing can be done about a Request that has ended, so its lost emails are no news after this.
   */
  private static final Duration LOST_AFTER_END = Duration.ofDays(14);

  /**
   * Nothing about the Patient.
   *
   * @param oldPractice as in {@link SupportRequest}
   * @param problem null when only a later release knows it
   * @param since when it began. For an email, when it was written
   */
  public record Stuck(
      UUID request,
      String reference,
      String newPractice,
      String oldPractice,
      SupportProblem problem,
      Instant since) {}

  /**
   * @param stuck the oldest first. A Request is there once for each problem
   * @param isMoreLeft whether there are more, which aren't shown
   */
  public record Found(List<Stuck> stuck, boolean isMoreLeft) {}

  private final Transactions transactions;
  private final Clock clock;

  public SupportProblems(Transactions transactions, Clock clock) {
    this.transactions = transactions;
    this.clock = clock;
  }

  public Found find() {
    return LimitedTime.run(
        transactions,
        PracticeScope.PLATFORM,
        "The problems of Requests",
        connection -> {
          var now = clock.instant();
          var before =
              List.of(
                  SettingValues.time(connection, Setting.SCAN_LATE),
                  ScanWork.CHECK_LATE,
                  RemovalWork.TOO_LONG,
                  ReleaseWork.TOO_LONG,
                  ReleaseWork.END_TOO_LATE,
                  Disposal.LONGEST_WAIT,
                  SENDING_LATE,
                  TRYING_LATE,
                  LOST_AFTER_END);
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT found_id, found_reference, found_new_practice, found_old_practice,
                    found_kind, found_since
                  FROM transfers.support_problems(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                  ORDER BY found_since, found_id, found_kind\
                  """)) {
            for (var place = 0; place < before.size(); place++) {
              SupportViews.setMoment(question, place + 1, now.minus(before.get(place)));
            }
            question.setInt(before.size() + 1, SHOWN + 1);
            var found = new ArrayList<Stuck>();
            try (var answer = question.executeQuery()) {
              while (answer.next()) {
                found.add(
                    new Stuck(
                        answer.getObject("found_id", UUID.class),
                        answer.getString("found_reference"),
                        answer.getString("found_new_practice"),
                        answer.getString("found_old_practice"),
                        Known.of(SupportProblem.class, answer.getString("found_kind")),
                        SupportViews.momentIn(answer, "found_since")));
              }
            }
            return new Found(found.stream().limit(SHOWN).toList(), found.size() > SHOWN);
          }
        });
  }
}
