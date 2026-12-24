package com.filesacross.core.names;

import java.net.IDN;
import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The one check of a domain that somebody typed, in an email address or a link. It is kept in its
 * form for DNS, such as "xn--bcher-kva.example" for "bücher.example".
 */
public record DomainName(String value) {

  /** The longest that DNS allows. */
  private static final int LONGEST = 253;

  private static final Pattern SHAPE = Pattern.compile("[a-z0-9-]+(\\.[a-z0-9-]+)+");

  /**
   * Nothing when it can't be written so, or when it would become the domain of somebody else: the
   * rules turn "straße" into "strasse", which can be another one.
   *
   * @param typed in small letters
   */
  public static Optional<DomainName> of(String typed) {
    var domain = Normalizer.normalize(typed, Normalizer.Form.NFC);
    try {
      var plain = IDN.toASCII(domain, IDN.USE_STD3_ASCII_RULES);
      var same = plain.equals(domain) || IDN.toUnicode(plain).equals(domain);
      return same && plain.length() <= LONGEST && SHAPE.matcher(plain).matches()
          ? Optional.of(new DomainName(plain))
          : Optional.empty();
    } catch (IllegalArgumentException e) {
      return Optional.empty(); // for example a part of more than 63 characters
    }
  }
}
