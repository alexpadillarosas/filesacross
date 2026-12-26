package com.filesacross.transfers.requests;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** How old a Patient is, on a day at the practice. */
public final class Age {

  private static final int ADULT = 18;

  private Age() {}

  /** Whoever was born on 29 February becomes older on 1 March in the other years. */
  public static boolean isUnder18(LocalDate born, LocalDate today) {
    return ChronoUnit.YEARS.between(born, today) < ADULT;
  }
}
