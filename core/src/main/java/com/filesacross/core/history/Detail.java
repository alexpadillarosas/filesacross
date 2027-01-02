package com.filesacross.core.history;

import static java.util.stream.Collectors.joining;

import com.filesacross.core.gate.Role;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * One structured detail of a History entry. Its value can only be a number, a day, one of our own
 * fixed words or the ID of a file or a practice, so a name or a code can't get in (AD-6). The one
 * exception is what a practice says about itself, and what a check of it found: there the History
 * keeps the old and the new value. The other is the address that an invitation went to.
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
    /** On which something was signed, or was to be. */
    DEVICE,
    /** Which kind of person signed something, and never who that was. */
    SIGNER,
    COMPUTERS,
    PASSKEYS,
    SESSIONS,
    /** Which one of a practice. */
    CHECK,
    /** With what somebody compared the details of a private person. Never what they saw. */
    PRIVATE_PERSON_CHECK,
    ROLE,
    STATUS,
    /** What somebody chose from a short list as the reason. Never their own words. */
    CHOICE,
    /** Which parts changed, without what they say, because that is about a private person. */
    CHANGED,
    SETTING,
    VALUE,
    /** Where the value of a setting came from: chosen, or the standard one. */
    SOURCE,
    /** How many open pieces of work a new value was used for. */
    OPEN_WORK,
    /** The last day for something. */
    DEADLINE,
    /** Which email. */
    TEMPLATE,
    /** Of its words. What they say is stored beside the History. */
    VERSION,
    /** Of a practice that the Super Admin acts in. */
    PAGE,
    /** How many, and never which. */
    FILES,
    /** Which one of several that come one after the other. */
    NUMBER,
    /** Of what was sent at different times, which time. */
    ROUND,
    /** Which one, as our own ID. Never its name. */
    FILE,
    /** Whose request the Super Admin looked at, as our own ID. Never its name. */
    PRACTICE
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
    PALETTE,
    PUBLIC_PAGE_ADDRESS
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

  /**
   * Of an invitation. Whoever can read emails to that address can join the practice, so its people
   * must see it.
   */
  public enum OfInvitation {
    EMAIL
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

  /** One file of a private person. Only our own ID of it. */
  public static Detail file(UUID id) {
    return new Detail(Name.FILE, '"' + id.toString() + '"');
  }

  /** Only our own ID of it. */
  public static Detail practice(UUID id) {
    return new Detail(Name.PRACTICE, '"' + id.toString() + '"');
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

  /**
   * @param before null for a new one
   */
  public static Detail changed(OfInvitation what, String before, String after) {
    return change(what, before, after);
  }

  public static Detail changed(Role before, Role after) {
    return change(Name.ROLE, before.name(), after.name());
  }

  /**
   * @param before null for something new
   * @param after null for something that is gone
   */
  public static Detail changed(Name name, Enum<?> before, Enum<?> after) {
    return change(name, before == null ? null : before.name(), after == null ? null : after.name());
  }

  public static Detail changed(Name name, long before, long after) {
    return new Detail(name, "{\"OLD\":%d,\"NEW\":%d}".formatted(before, after));
  }

  /**
   * @param before null when there was none
   * @param after null when there is none any more
   */
  public static Detail changed(Name name, LocalDate before, LocalDate after) {
    return change(
        name, before == null ? null : before.toString(), after == null ? null : after.toString());
  }

  public static Detail of(Name name, Collection<? extends Enum<?>> values) {
    return new Detail(
        name,
        values.stream().map(value -> '"' + value.name() + '"').collect(joining(",", "[", "]")));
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
        .collect(joining(",", "{", "}"));
  }
}
