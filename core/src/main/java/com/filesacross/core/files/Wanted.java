package com.filesacross.core.files;

import java.time.LocalDate;

/**
 * The person that a file must be about.
 *
 * @param name the whole one
 * @param previous another one that is right as well, or null
 */
public record Wanted(String name, String previous, LocalDate birth) {

  /** Nothing of it, because this can get into a log. */
  @Override
  public String toString() {
    return "Wanted";
  }
}
