package com.filesacross.core.email;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** The words of one kind of email, with its fields in braces. */
public record EmailText(String subject, String body) {

  private static final Pattern LINE_END = Pattern.compile("\\r\\n?");

  /** What people paste without knowing it. It says the same as a plain space. */
  private static final Pattern OTHER_SPACE = Pattern.compile("[\\t\\u00A0\\u202F]");

  /** Without what nobody sees at the ends, so that the same words are always the same text. */
  static EmailText cleaned(String subject, String body) {
    return new EmailText(plain(subject).strip(), withoutEnds(plain(body)));
  }

  private static String plain(String typed) {
    var text = Normalizer.normalize(typed == null ? "" : typed, Normalizer.Form.NFC);
    return OTHER_SPACE.matcher(LINE_END.matcher(text).replaceAll("\n")).replaceAll(" ");
  }

  private static String withoutEnds(String body) {
    var lines = new StringBuilder();
    body.lines().forEach(line -> lines.append(line.stripTrailing()).append('\n'));
    return lines.toString().strip();
  }
}
