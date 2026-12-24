package com.filesacross.core.signin;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** The one check of an email address (Q-23). Capitals don't make a different address. */
public record EmailAddress(String value) {

  /** The longest address that email itself allows. */
  private static final int LONGEST = 254;

  /** Every kind of space, and characters that nobody can see. Copied text often has them. */
  private static final Pattern UNSEEN_AT_THE_ENDS =
      Pattern.compile("^[\\p{Z}\\p{C}]+|[\\p{Z}\\p{C}]+$");

  private static final Pattern SHAPE =
      Pattern.compile("[^@\\p{Z}\\p{C}]{1,64}@[^@\\p{Z}\\p{C}.]+(\\.[^@\\p{Z}\\p{C}.]+)+");

  /** Nothing when it isn't an address. */
  public static Optional<EmailAddress> of(String typed) {
    if (typed == null || typed.length() > LONGEST) {
      return Optional.empty();
    }
    var value =
        Normalizer.normalize(UNSEEN_AT_THE_ENDS.matcher(typed).replaceAll(""), Normalizer.Form.NFC)
            .toLowerCase(Locale.ROOT);
    return value.length() <= LONGEST && SHAPE.matcher(value).matches()
        ? Optional.of(new EmailAddress(value))
        : Optional.empty();
  }
}
