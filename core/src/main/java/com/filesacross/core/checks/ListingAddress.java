package com.filesacross.core.checks;

import com.filesacross.core.names.DomainName;
import com.filesacross.core.names.Pasted;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * The one check of the address of a public listing (Q-23). It is only ever a link that a person
 * opens, so it is https at a named website, and shows honestly where it leads. We never open it.
 */
public record ListingAddress(String value) {

  /** Also in the database. */
  private static final int LONGEST = 2000;

  /** Characters inside words that nobody can see. Copied text has them. */
  private static final Pattern UNSEEN = Pattern.compile("\\p{Cf}+");

  private static final Pattern WEBSITE = Pattern.compile("(?i:https)://([^/?#\\\\@:]+)");

  private static final Pattern REST = Pattern.compile("([/?#][^\\p{Z}\\p{Cc}\\p{Cs}]*)?");

  /** The end of a number such as 192.0.2.1 or 192.0.2.0x1, which names no website. */
  private static final Pattern ENDS_WITH_NUMBER = Pattern.compile(".*\\.([0-9]+|0x[0-9a-f]*)");

  /** What browsers allow in an address, but its standard doesn't. A "%" alone too. */
  private static final Pattern NOT_IN_STANDARD =
      Pattern.compile("[\"<>\\\\^`{|}\\[\\]]|%(?![0-9A-Fa-f]{2})|(?<=#.{0,2000})#");

  private static final Pattern NOT_ASCII = Pattern.compile("[^\\x00-\\x7F]+");

  /**
   * Nothing when it isn't one. Only the ends and the website are cleaned. Everything after the
   * website stays as it was pasted, because any change there could lead to another page.
   */
  public static Optional<ListingAddress> of(String typed) {
    if (typed == null || typed.length() > LONGEST) {
      return Optional.empty();
    }
    var address = Pasted.withoutUnseenEnds(typed);
    int end = endOfWebsite(address);
    var rest = address.substring(end);
    if (!REST.matcher(rest).matches()) {
      return Optional.empty();
    }
    var website =
        WEBSITE.matcher(UNSEEN.matcher(Pasted.plain(address.substring(0, end))).replaceAll(""));
    if (!website.matches()) {
      return Optional.empty();
    }
    return DomainName.of(website.group(1).toLowerCase(Locale.ROOT))
        .map(DomainName::value)
        .filter(domain -> !ENDS_WITH_NUMBER.matcher(domain).matches())
        .map(domain -> "https://" + domain + inStandard(rest))
        .filter(value -> value.length() <= LONGEST)
        .map(ListingAddress::new);
  }

  /**
   * Without a website, this is the start. A loop, because a pattern can take long for odd texts.
   */
  private static int endOfWebsite(String address) {
    int slashes = address.indexOf('/');
    if (slashes < 0 || !address.startsWith("//", slashes)) {
      return 0;
    }
    int end = slashes + 2;
    while (end < address.length() && "/?#\\".indexOf(address.charAt(end)) < 0) {
      end++;
    }
    return end;
  }

  /** The same address, written as its standard wants it. */
  private static String inStandard(String rest) {
    var allowed = NOT_IN_STANDARD.matcher(rest).replaceAll(ListingAddress::encoded);
    return NOT_ASCII.matcher(allowed).replaceAll(ListingAddress::encoded);
  }

  private static String encoded(MatchResult signs) {
    return HexFormat.of()
        .withUpperCase()
        .withPrefix("%")
        .formatHex(signs.group().getBytes(StandardCharsets.UTF_8));
  }
}
