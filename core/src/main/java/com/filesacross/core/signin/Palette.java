package com.filesacross.core.signin;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The colours of the staff screens. Their values are in ui-tokens. Never of a page that others see.
 */
public enum Palette {
  BLUE,
  WHITE,
  EUCALYPTUS,
  LAVENDER,
  SUNSET,
  SEA,
  LAGOON,
  MANGO,
  FLAMINGO;

  /**
   * What an account and its practice hold. Only here is decided which one counts.
   *
   * @param own what the person chose, or null for the same as the practice
   * @param ofPractice what the practice chose, or null when it never did or there is none
   * @param version goes up with each choice of the person
   */
  public record Stored(Palette own, Palette ofPractice, int version) {

    /** What the person sees. */
    public Palette shown() {
      return own != null ? own : start();
    }

    /** What somebody sees who never chose. */
    public Palette start() {
      return ofPractice != null ? ofPractice : LAVENDER;
    }

    /**
     * @param first of three columns: the one of the person, the one of the practice, the version
     */
    static Stored read(ResultSet answer, int first) throws SQLException {
      return new Stored(
          of(answer.getString(first)), of(answer.getString(first + 1)), answer.getInt(first + 2));
    }
  }

  /**
   * @param stored null when nothing was chosen
   */
  public static Palette of(String stored) {
    return stored == null ? null : valueOf(stored);
  }
}
