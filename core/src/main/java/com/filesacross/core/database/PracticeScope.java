package com.filesacross.core.database;

import java.util.Objects;
import java.util.UUID;

/**
 * Whose rows a transaction can see and change (AD-3). It comes from a session, or from what a
 * lookup function found, and never from what somebody sends. There are only these four kinds.
 */
public final class PracticeScope {

  /** Before the practice is known: tables that belong to practices are empty and take no row. */
  public static final PracticeScope NONE = new PracticeScope("", "");

  /** Only what belongs to no practice, such as the account of the Super Admin. */
  public static final PracticeScope PLATFORM = new PracticeScope("platform", "");

  private final String setting;
  private final String helped;

  private PracticeScope(String setting, String helped) {
    this.setting = setting;
    this.helped = helped;
  }

  /**
   * @param practice as the database stores it: null for something that belongs to no practice
   */
  public static PracticeScope of(UUID practice) {
    return practice == null ? PLATFORM : new PracticeScope(practice.toString(), "");
  }

  /**
   * For the Super Admin who helps a practice with its settings and accounts. The database shows
   * only those, and nothing about a Request: this isn't the scope of the practice, so every table
   * is closed unless a policy opens it for this kind.
   */
  public static PracticeScope helping(UUID practice) {
    return new PracticeScope("", practice.toString());
  }

  /** What the policies of the database read. */
  String setting() {
    return setting;
  }

  /** The same for {@link #helping}, and empty for every other kind. */
  String helped() {
    return helped;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof PracticeScope scope
        && scope.setting.equals(setting)
        && scope.helped.equals(helped);
  }

  @Override
  public int hashCode() {
    return Objects.hash(setting, helped);
  }
}
