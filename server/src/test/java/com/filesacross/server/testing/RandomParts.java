package com.filesacross.server.testing;

import java.util.regex.Pattern;

/**
 * Random parts of a text can hold any digits, so a short text like "1961" is sometimes found in an
 * ID. Without them, it is only found where somebody put it. Never for a search for an ID itself.
 */
public final class RandomParts {

  /** A whole ID, or a whole SHA-256. Also understood by PostgreSQL. */
  static final String PATTERN =
      "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}|(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])";

  private static final Pattern RANDOM = Pattern.compile(PATTERN);

  private RandomParts() {}

  /** Everything else stays as it is, also what is joined to one of them. */
  public static String withoutIds(String text) {
    return RANDOM.matcher(text).replaceAll("(random)");
  }
}
