package com.filesacross.core.signin;

import java.net.IDN;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The one check of an email address (Q-23). Capitals don't make a different address, and the domain
 * is kept in its form for DNS, such as "xn--bcher-kva.example" for "bücher.example". So one mailbox
 * is always written in one way.
 */
public record EmailAddress(String value) {

  /** The longest address that email itself allows. */
  private static final int LONGEST = 254;

  /** Every kind of space, and characters that nobody can see. Copied text often has them. */
  private static final Pattern UNSEEN_AT_THE_ENDS =
      Pattern.compile("^[\\p{Z}\\p{C}]+|[\\p{Z}\\p{C}]+$");

  /** Letters, digits and signs as wide as a Chinese character: the same ones in another form. */
  private static final Pattern WIDE = Pattern.compile("[\uFF01-\uFF5E]");

  private static final int WIDE_TO_PLAIN = 0xFF01 - '!';

  /** Before the @: only what needs no quotes in an email. */
  private static final Pattern NAME =
      Pattern.compile("(?=.{1,64}$)[a-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*");

  private static final Pattern DOMAIN = Pattern.compile("[a-z0-9-]+(\\.[a-z0-9-]+)+");

  /** Nothing when it isn't an address. */
  public static Optional<EmailAddress> of(String typed) {
    if (typed == null || typed.length() > LONGEST) {
      return Optional.empty();
    }
    var plain =
        WIDE.matcher(UNSEEN_AT_THE_ENDS.matcher(typed).replaceAll(""))
            .replaceAll(wide ->
                java.util.regex.Matcher.quoteReplacement(
                    Character.toString(wide.group().charAt(0) - WIDE_TO_PLAIN)))
            .toLowerCase(Locale.ROOT);
    var at = plain.indexOf('@');
    if (at < 0 || !NAME.matcher(plain.substring(0, at)).matches()) {
      return Optional.empty();
    }
    return forDns(Normalizer.normalize(plain.substring(at + 1), Normalizer.Form.NFC))
        .map(domain -> plain.substring(0, at + 1) + domain)
        .filter(value -> value.length() <= LONGEST)
        .map(EmailAddress::new);
  }

  /**
   * Nothing when it can't be written so, or when it would become the domain of somebody else: the
   * rules turn "straße" into "strasse", which can be another one.
   */
  private static Optional<String> forDns(String domain) {
    try {
      var plain = IDN.toASCII(domain, IDN.USE_STD3_ASCII_RULES);
      var same = plain.equals(domain) || IDN.toUnicode(plain).equals(domain);
      return same && DOMAIN.matcher(plain).matches() ? Optional.of(plain) : Optional.empty();
    } catch (IllegalArgumentException e) {
      return Optional.empty(); // for example a part of more than 63 characters
    }
  }
}
