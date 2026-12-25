package com.filesacross.core.history;

import com.filesacross.core.gate.Role;
import java.util.List;
import java.util.stream.Collectors;

/**
 * One structured detail of a History entry. Its value can only be a number or one of our own fixed
 * words, so a name or a code can't get in (AD-6). The one exception is what a practice says about
 * itself, and what a check of it found: there the History keeps the old and the new value.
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
    SESSIONS,
    /** Which one of a practice. */
    CHECK,
    ROLE
  }

  /**
   * The details of a practice. They are meant to be about the business, but nobody can be sure: a
   * name or an address can also belong to one person.
   */
  public enum OfPractice {
    NAME,
    PHONE,
    REPLY_INBOX,
    SOFTWARE,
    COLOUR,
    STATE,
    TIME_ZONE,
    /** Of the screens of its team. */
    PALETTE
  }

  /** What a check of a practice found. */
  public enum OfCheck {
    /** The name that the register shows for the ABN. */
    REGISTER_NAME,
    LISTING,
    /** The ID of the person who was confirmed. */
    PRACTICE_ADMIN,
    /** The checked number of the practice. */
    NUMBER_CALLED
  }

  private final Enum<?> name;
  private final String json;

  private Detail(Enum<?> name, String json) {
    this.name = name;
    this.json = json;
  }

  public static Detail of(Name name, Enum<?> value) {
    return new Detail(name, '"' + value.name() + '"');
  }

  public static Detail of(Name name, long value) {
    return new Detail(name, Long.toString(value));
  }

  /**
   * @param before null when there was none
   * @param after null when there is none any more
   */
  public static Detail changed(OfPractice what, String before, String after) {
    return change(what, before, after);
  }

  /**
   * @param before null when there was none
   */
  public static Detail changed(OfCheck what, String before, String after) {
    return change(what, before, after);
  }

  public static Detail changed(Role before, Role after) {
    return change(Name.ROLE, before.name(), after.name());
  }

  private static Detail change(Enum<?> what, String before, String after) {
    return new Detail(what, "{\"OLD\":%s,\"NEW\":%s}".formatted(text(before), text(after)));
  }

  /** As JSON. The values were cleaned before, but a name can hold quotes. */
  private static String text(String value) {
    if (value == null) {
      return "null";
    }
    var json = new StringBuilder("\"");
    for (var character : value.toCharArray()) {
      if (character == '"' || character == '\\') {
        json.append('\\').append(character);
      } else if (character < ' ') {
        json.append("\\u%04x".formatted((int) character));
      } else {
        json.append(character);
      }
    }
    return json.append('"').toString();
  }

  /** The names need no escaping, because names of enums have no special characters. */
  static String asJson(List<Detail> details) {
    return details.stream()
        .map(detail -> '"' + detail.name.name() + "\":" + detail.json)
        .collect(Collectors.joining(",", "{", "}"));
  }
}
