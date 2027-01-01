package com.filesacross.transfers.filecheck;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

/**
 * The person that a file must be about: the name of now, perhaps one of before, and the date of
 * birth.
 */
final class Wanted {

  private final List<PersonName> names;
  private final List<PersonName> whole;
  private final LocalDate birth;

  /**
   * @param previous or null
   */
  Wanted(String name, String previous, LocalDate birth) {
    var now = PersonName.of(name);
    var before = PersonName.of(previous == null ? "" : previous);
    this.names = Stream.of(now, before).filter(one -> !one.isEmpty()).toList();
    this.whole = names.stream().filter(one -> one == now || one.sharesWord(now)).toList();
    this.birth = birth;
  }

  /** None of them is empty. There can be none at all. */
  List<PersonName> names() {
    return names;
  }

  /**
   * Those that say by themselves who it is. One of before without a word of the name of now is only
   * a surname, however many words it has ("van der Berg"), and others have that one, too.
   */
  List<PersonName> whole() {
    return whole;
  }

  LocalDate birth() {
    return birth;
  }

  /** Neither name nor date, because this can get into a log. */
  @Override
  public String toString() {
    return "Wanted";
  }
}
