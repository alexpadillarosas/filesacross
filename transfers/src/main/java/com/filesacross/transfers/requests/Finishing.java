package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.files.IncomingFiles;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * The one answer to whether an Old Practice that began in time can still finish, although the time
 * of its link is over. It can while what it sent is being checked, or while a file is there that
 * was begun before. No new one is taken after the end, so this lasts only as long as a file that
 * nobody sent is kept. Nobody finishes a draft once its address has another confirmation, because
 * then the link never opens again. Nothing is stored about any of it.
 */
final class Finishing {

  /** SQL: the address of the Request "r" still has the confirmation with which it was sent. */
  private static final String IS_SAME_ADDRESS =
      """
      EXISTS (SELECT FROM transfers.directory_address a
        WHERE a.entry_id = r.entry_id AND a.mark = r.sent_mark)\
      """;

  private Finishing() {}

  /**
   * SQL: the same for the Request "r", once the time of its link is over.
   *
   * @param end of the link, as SQL, and so is the moment
   */
  static String sql(String end, String now) {
    return """
    (%s OR r.status IN ('OPENED', 'CANNOT_UPLOAD') AND EXISTS (
      SELECT FROM transfers.delivery v WHERE v.request_id = r.id AND v.sent_at IS NULL AND %s)
      AND %s)\
    """
        .formatted(
            FilesStage.IS_CHECKED, IncomingFiles.hasOneFrom("v.id", end, now), IS_SAME_ADDRESS);
  }

  /**
   * @param status of the Request, or null
   * @param link of the Request, from the same moment
   */
  static boolean is(Connection connection, UUID request, Status status, Link link, Instant now)
      throws SQLException {
    if (!link.isTimeOver() || link.isEnded() || status == null) {
      return false;
    }
    return switch (status) {
      case BEING_CHECKED -> true;
      // A missing file that was added in time. What nobody sent by then ends.
      case RECEIVED -> FilesStage.of(connection, request) == FilesStage.CHECKING;
      case OPENED, CANNOT_UPLOAD -> {
        var draft = DeliveryRows.draft(connection, request);
        yield draft.isPresent()
            && IncomingFiles.hasOneFrom(connection, draft.get(), link.until(), now)
            && isSameAddress(connection, request);
      }
      default -> false;
    };
  }

  private static boolean isSameAddress(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT " + IS_SAME_ADDRESS + " FROM transfers.request r WHERE r.id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }
}
