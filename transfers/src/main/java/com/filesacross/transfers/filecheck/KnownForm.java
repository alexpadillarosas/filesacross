package com.filesacross.transfers.filecheck;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Optional;

/**
 * Where an export of one program says whom it is about. Only such a form can refuse a file as
 * somebody else's. Every other XML is asked about.
 *
 * <p>No real form is here yet: each needs an example of the program that writes it. The only one is
 * invented, so that what runs in production is what is tested.
 *
 * @param root the outermost element, without a namespace
 * @param version what its attribute "version" says
 * @param person the way from there to each person that it is about. People that it only mentions
 *     don't stand there
 * @param name the element in a person with the whole name, in one piece or in several elements
 * @param birth the one with the date of birth
 * @param date how that one is written
 */
record KnownForm(
    String root,
    String version,
    List<String> person,
    String name,
    String birth,
    DateTimeFormatter date) {

  private static final List<KnownForm> ALL =
      List.of(
          new KnownForm(
              "inventedExport",
              "1",
              List.of("inventedExport", "patient"),
              "name",
              "dateOfBirth",
              DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)));

  static Optional<KnownForm> of(String root, String version) {
    return ALL.stream()
        .filter(form -> form.root.equals(root) && form.version.equals(version))
        .findFirst();
  }

  /** Null unless it is a real day, written in the way of this form. */
  LocalDate dayOf(String text) {
    try {
      return LocalDate.parse(text, date);
    } catch (DateTimeException _) {
      return null;
    }
  }
}
