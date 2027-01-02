package com.filesacross.core.email;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import org.jboss.logging.Logger;

/**
 * The only way to an email's {@link Letter}: with the words that the Super Admin chose last (G-25),
 * or the standard ones.
 */
public final class Wordings {

  private static final Logger LOG = Logger.getLogger(Wordings.class);

  /**
   * The newest version of one kind.
   *
   * @param version 0 when nobody ever changed it
   * @param text null for the standard words
   */
  record Newest(int version, EmailText text) {}

  private Wordings() {}

  /**
   * @param values exactly the fields of the template, without the secret one
   */
  public static Letter letter(Connection connection, Template template, Map<Field, String> values)
      throws SQLException {
    return letter(connection, template, values, Letter.OURS);
  }

  /**
   * @param values as above
   * @param standard of the module that brings its own
   */
  public static Letter letter(
      Connection connection, Template template, Map<Field, String> values, Letter.Words standard)
      throws SQLException {
    var text = newest(connection, template).text();
    if (text != null && !WordsCheck.of(template, standard, text).isEmpty()) {
      // Another release has other fields or sentences. An email without them would be wrong.
      LOG.errorf(
          "The chosen words for %s don't fit any more, so it has the standard ones", template);
      text = null;
    }
    return Letter.of(template, values, text == null ? standard.text(template) : text);
  }

  /** With words that may not be saved yet, and invented values. No such letter is ever sent. */
  public static Letter example(Template template, Map<Field, String> values, EmailText text) {
    return Letter.of(template, values, text);
  }

  static Newest newest(Connection connection, Template template) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT version, subject, body FROM core.email_wording WHERE template = ?
            ORDER BY version DESC LIMIT 1\
            """)) {
      question.setString(1, template.name());
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? new Newest(answer.getInt(1), textOf(answer.getString(2), answer.getString(3)))
            : new Newest(0, null);
      }
    }
  }

  static EmailText textOf(String subject, String body) {
    return subject == null || body == null ? null : new EmailText(subject, body);
  }
}
