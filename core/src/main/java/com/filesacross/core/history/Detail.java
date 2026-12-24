package com.filesacross.core.history;

import java.util.List;
import java.util.stream.Collectors;

/**
 * One structured detail of a History entry. Its value can only be a number or one of our own fixed
 * words, so a name, a code or an email address can't get in (AD-6).
 */
public final class Detail {

  /** What a detail is about. */
  public enum Name {
    REASON,
    WRONG_TRIES,
    MINUTES,
    DAYS,
    /** How somebody signed in. */
    METHOD,
    COMPUTERS,
    SESSIONS
  }

  private final Name name;
  private final String json;

  private Detail(Name name, String json) {
    this.name = name;
    this.json = json;
  }

  public static Detail of(Name name, Enum<?> value) {
    return new Detail(name, '"' + value.name() + '"');
  }

  public static Detail of(Name name, long value) {
    return new Detail(name, Long.toString(value));
  }

  /** Needs no escaping, because names of enums and numbers have no special characters. */
  static String asJson(List<Detail> details) {
    return details.stream()
        .map(detail -> '"' + detail.name.name() + "\":" + detail.json)
        .collect(Collectors.joining(",", "{", "}"));
  }
}
