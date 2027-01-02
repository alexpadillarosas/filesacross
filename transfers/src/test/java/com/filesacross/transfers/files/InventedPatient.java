package com.filesacross.transfers.files;

import java.time.LocalDate;

/** Somebody who doesn't exist. Every invented file is about one of these. */
public record InventedPatient(String name, LocalDate birth) {

  public static final InventedPatient ZEBEDEE =
      new InventedPatient("Zebedee Quillfeather", LocalDate.of(1984, 3, 9));
  public static final InventedPatient OTHER =
      new InventedPatient("Marigold Thistlewood", LocalDate.of(1951, 11, 27));
}
