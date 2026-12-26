package com.filesacross.core.signin;

import com.filesacross.core.names.DomainName;
import com.filesacross.core.names.Pasted;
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

  /** Before the @: only what needs no quotes in an email. */
  private static final Pattern NAME =
      Pattern.compile("(?=.{1,64}$)[a-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*");

  /** Nothing when it isn't an address. */
  public static Optional<EmailAddress> of(String typed) {
    if (typed == null || typed.length() > LONGEST) {
      return Optional.empty();
    }
    var plain = Pasted.plain(typed).toLowerCase(Locale.ROOT);
    var at = plain.indexOf('@');
    if (at < 0 || !NAME.matcher(plain.substring(0, at)).matches()) {
      return Optional.empty();
    }
    return DomainName.of(plain.substring(at + 1))
        .map(domain -> plain.substring(0, at + 1) + domain.value())
        .filter(value -> value.length() <= LONGEST)
        .map(EmailAddress::new);
  }
}
