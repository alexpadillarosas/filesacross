package com.filesacross.core.database;

import java.util.UUID;

/**
 * Whose rows a transaction can see and change (AD-3). It comes from a session, or from what a
 * lookup function found, and never from what somebody sends. There are only these three kinds.
 */
public final class PracticeScope {

  /** Before the practice is known: tables that belong to practices are empty and take no row. */
  public static final PracticeScope NONE = new PracticeScope("");

  /** Only what belongs to no practice, such as the account of the Super Admin. */
  public static final PracticeScope PLATFORM = new PracticeScope("platform");

  private final String setting;

  private PracticeScope(String setting) {
    this.setting = setting;
  }

  /**
   * @param practice as the database stores it: null for something that belongs to no practice
   */
  public static PracticeScope of(UUID practice) {
    return practice == null ? PLATFORM : new PracticeScope(practice.toString());
  }

  /** What the policies of the database read. */
  String setting() {
    return setting;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof PracticeScope scope && scope.setting.equals(setting);
  }

  @Override
  public int hashCode() {
    return setting.hashCode();
  }
}
