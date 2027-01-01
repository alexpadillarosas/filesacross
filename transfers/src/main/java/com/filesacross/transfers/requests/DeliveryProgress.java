package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.IncomingFiles.Progress;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedFiles.Open;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * How far a sent Delivery is, and until when it can go on (AD-7). The one answer for the page and
 * for {@link DeliveryWork}, asked anew each time, because every setting in it can change.
 *
 * <p>Nobody waits for a person while files are checked, so that time runs on whatever happens. The
 * time for an answer stands still while the practice is suspended or the address is on hold,
 * because nobody can answer then. It begins again with each question and with each answer, so that
 * an answer never leaves less time for the next one. Even so, no file is kept longer than {@link
 * IncomingFiles#LONGEST_KEPT}.
 *
 * @param refused those that nobody has answered about
 * @param checkedBy when the checks must have ended, as long as one of them goes on
 * @param answerBy when the answers must be there, or null when nothing is asked
 * @param latest until when its oldest file can stay at all
 * @param givenUp how many files the net has removed already
 */
record DeliveryProgress(
    Progress files,
    Open refused,
    Instant checkedBy,
    Instant answerBy,
    Instant latest,
    int givenUp) {

  static DeliveryProgress of(
      Connection connection, UUID request, DeliveryRows.Row delivery, Instant now)
      throws SQLException {
    var files = IncomingFiles.progress(connection, delivery.id());
    var refused = RefusedFiles.open(connection, delivery.id());
    var latest =
        files.oldest() == null ? Instant.MAX : files.oldest().plus(IncomingFiles.LONGEST_KEPT);
    return new DeliveryProgress(
        files,
        refused,
        earlier(
            delivery.sent().at().plus(SettingValues.time(connection, Setting.LONGEST_CHECK)),
            latest),
        refused.count() == 0 && files.asking() == 0
            ? null
            : earlier(answerBy(connection, request, newest(refused, files, delivery), now), latest),
        latest,
        delivery.givenUp());
  }

  private static Instant earlier(Instant one, Instant other) {
    return one.isBefore(other) ? one : other;
  }

  /**
   * From when on the time for an answer counts: the newest open question, or the last answer. The
   * files were sent before that, or at the same moment.
   */
  private static Instant newest(Open refused, Progress files, DeliveryRows.Row delivery) {
    return Stream.of(delivery.sent().at(), files.asked(), refused.newest(), delivery.answeredAt())
        .filter(Objects::nonNull)
        .max(Comparator.naturalOrder())
        .orElseThrow();
  }

  /** As the time of a link, so it stands still for the same things. */
  private static Instant answerBy(Connection connection, UUID request, Instant asked, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT core.end_with_stops(?, ?, ?, sent_mark) FROM transfers.request WHERE id = ?\
            """)) {
      question.setObject(1, asked.atOffset(ZoneOffset.UTC));
      question.setObject(
          2,
          asked
              .plus(SettingValues.time(connection, Setting.QUESTION_UNANSWERED))
              .atOffset(ZoneOffset.UTC));
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      question.setObject(4, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getObject(1, OffsetDateTime.class).toInstant();
      }
    }
  }

  /** Whether the sender must say something. Not when nothing is left that could go on. */
  boolean hasQuestion() {
    return questions() > 0;
  }

  /** About how many files: what to do about a refused one, or whose one is. */
  int questions() {
    return files.there() == 0 ? 0 : refused.count() + files.asking();
  }

  /**
   * Why it can't go on, or null when it can. A check that runs too long comes first, and until all
   * have ended, nobody can say that none was accepted.
   */
  ReturnedWhy ending(Instant now) {
    if (files.there() == 0) {
      return endingWithoutFiles(now);
    }
    if (files.checking() > 0 && !now.isBefore(checkedBy)) {
      return ReturnedWhy.NOT_CHECKED;
    }
    if (hasQuestion()) {
      return now.isBefore(answerBy) ? null : ReturnedWhy.NO_ANSWER;
    }
    // All have passed, or their checks go on. Nobody took them further, and no file stays longer.
    return now.isBefore(latest) ? null : ReturnedWhy.NOT_CHECKED;
  }

  /** Nothing is left that could go on. Only when no good one was removed was none accepted. */
  private ReturnedWhy endingWithoutFiles(Instant now) {
    if (refused.count() == 0) {
      return ReturnedWhy.NOT_CHECKED;
    }
    if (givenUp == 0) {
      return ReturnedWhy.ALL_REFUSED;
    }
    return now.isBefore(answerBy) ? ReturnedWhy.NOT_CHECKED : ReturnedWhy.NO_ANSWER;
  }

  /** When it ends unless something happens. */
  Instant end() {
    var last = answerBy == null ? latest : answerBy;
    return files.checking() > 0 ? earlier(checkedBy, last) : last;
  }
}
