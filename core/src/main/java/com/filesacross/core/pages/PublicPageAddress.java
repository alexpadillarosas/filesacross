package com.filesacross.core.pages;

import com.filesacross.core.details.AustralianState;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The address of a public page, which is the part after {@code /p/}: what it can be, and what is
 * proposed when it can't be that.
 */
public final class PublicPageAddress {

  /** These three are also in the database. */
  private static final int SHORTEST = 3;

  private static final int LONGEST = 60;

  /** A hundred numbers each. After that, nothing is proposed. */
  static final int ROUNDS = 10;

  /** The longest thing that is put at the end of a proposal, which is "-1001". */
  private static final int LONGEST_END = 5;

  private static final Pattern SHAPE = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

  private static final Pattern LETTER = Pattern.compile("[a-z]");

  /** What accents and the like become when they are taken apart. */
  private static final Pattern MARKS = Pattern.compile("\\p{M}+");

  /** They are inside words, as in "St John's". */
  private static final Pattern APOSTROPHES = Pattern.compile("['\u2018\u2019\u02BC`\u00B4]+");

  private static final Pattern NOT_ALLOWED = Pattern.compile("[^a-z0-9]+");
  private static final Pattern OTHER_LETTER = Pattern.compile("[\\p{L}&&[^a-z]]");

  /** When nothing is left of a name. */
  private static final String NAMELESS = "practice";

  /** As long as a name, so that nobody makes the server work on a long text. */
  private static final int LONGEST_TYPED = 200;

  private PublicPageAddress() {}

  static boolean hasShape(String address) {
    return address.length() >= SHORTEST
        && address.length() <= LONGEST
        && SHAPE.matcher(address).matches()
        && LETTER.matcher(address).find();
  }

  /**
   * What somebody opens. Capitals count as small letters there, because people type an address from
   * a poster. Nothing when no page can have it, which everybody may know.
   *
   * @param typed or null
   */
  static Optional<String> opened(String typed) {
    if (typed == null || typed.length() > LONGEST) {
      return Optional.empty();
    }
    var small = new StringBuilder();
    for (var character : typed.toCharArray()) {
      // Only these, because other alphabets have capitals of their own that turn into "k" or "i".
      var isCapital = character >= 'A' && character <= 'Z';
      small.append(isCapital ? (char) (character - 'A' + 'a') : character);
    }
    return Optional.of(small.toString()).filter(PublicPageAddress::hasShape);
  }

  /** The same for two addresses that somebody could confuse. Also in the database. */
  static String likeness(String address) {
    return address
        .replace("-", "")
        .replace('0', 'o')
        .replace('1', 'l')
        .replace('i', 'l')
        .replace("rn", "m");
  }

  /** What the proposals begin with: what was typed when it says something, or else the name. */
  static String baseOf(String typed, String name, ReservedAddresses reserved) {
    var wanted = typed == null ? "" : simple(typed);
    var parts = partsOf(wanted, reserved);
    return OTHER_LETTER.matcher(wanted).find() || parts.isEmpty()
        ? baseOf(partsOf(simple(name), reserved))
        : baseOf(parts);
  }

  /**
   * Some of the proposals, the best one first. Every one has the right shape and isn't reserved.
   *
   * @param base of {@link #baseOf}
   * @param state or null when the practice hasn't said it
   * @param round 0 for the first ones, then 1 and so on, until {@link #ROUNDS}
   */
  static List<String> proposals(
      String base, AustralianState state, int round, ReservedAddresses reserved) {
    var first =
        Stream.of(base, state == null ? base : with(base, state.name().toLowerCase(Locale.ROOT)));
    var numbered =
        IntStream.range(round * 100, (round + 1) * 100)
            .mapToObj(number -> with(base, Integer.toString(number + 2)));
    return (round == 0 ? Stream.concat(first, numbered) : numbered)
        .distinct()
        .filter(PublicPageAddress::hasShape)
        .filter(one -> !reserved.isIn(one))
        .toList();
  }

  /** In small letters without accents. Everything that isn't a letter or digit is still there. */
  private static String simple(String text) {
    var start = text.substring(0, Math.min(text.length(), LONGEST_TYPED));
    var apart = Normalizer.normalize(start, Normalizer.Form.NFKD);
    var plain = MARKS.matcher(apart).replaceAll("").toLowerCase(Locale.ROOT);
    return APOSTROPHES.matcher(plain).replaceAll("").replace("&", " and ");
  }

  private static List<String> partsOf(String simple, ReservedAddresses reserved) {
    return reserved.without(
        Arrays.stream(NOT_ALLOWED.split(simple)).filter(part -> !part.isEmpty()).toList());
  }

  private static String baseOf(List<String> parts) {
    var base = cut(String.join("-", parts), LONGEST);
    if (base.isEmpty()) {
      return NAMELESS;
    }
    // Also with the longest end, some letter is left.
    return LETTER.matcher(cut(base, LONGEST - LONGEST_END)).find()
        ? base
        : cut(NAMELESS + "-" + base, LONGEST);
  }

  private static String with(String base, String end) {
    return cut(base, LONGEST - end.length() - 1) + "-" + end;
  }

  /** At a hyphen, unless the first word alone is too long. */
  private static String cut(String address, int longest) {
    if (address.length() <= longest) {
      return address;
    }
    var hyphen = address.lastIndexOf('-', longest);
    return address.substring(0, hyphen > 0 ? hyphen : longest);
  }
}
