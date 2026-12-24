package com.filesacross.core.details;

import java.util.List;

/**
 * Every time zone that a practice can choose. A part of a state can have another one than the rest,
 * such as Broken Hill, and the islands belong to a state for their addresses.
 */
public final class TimeZones {

  /** The same as in the database. */
  public static final List<String> ALL =
      List.of(
          "Australia/Sydney",
          "Australia/Melbourne",
          "Australia/Brisbane",
          "Australia/Lindeman",
          "Australia/Adelaide",
          "Australia/Broken_Hill",
          "Australia/Darwin",
          "Australia/Perth",
          "Australia/Eucla",
          "Australia/Hobart",
          "Australia/Lord_Howe",
          "Pacific/Norfolk",
          "Indian/Christmas",
          "Indian/Cocos");

  private TimeZones() {}
}
