package com.filesacross.transfers.filecheck;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Compares everything in one file with the person that it must be about, and says the weakest
 * result of all. Only what is certain is refused: another date of birth, or the same one with
 * another name, in a form that is known. Everything else is asked about.
 */
final class Comparison {

  /** As the longest name that can be typed here. */
  private static final int LONGEST_NAME = 200;

  /**
   * The others are only counted by their result. An export names one person a few times at most.
   */
  private static final int MOST_KEPT = 50;

  private record Person(PersonName name, boolean isSame) {}

  private final Wanted wanted;
  private Compared weakest;

  /** Those with the same date of birth, and a name that fits at least in part. */
  private final List<Person> fitting = new ArrayList<>();

  /** Whether a PDF fits, which says it without a name that could be compared with others. */
  private boolean isInText;

  private boolean isSomebodyElseThere;
  private boolean areSeveralThere;

  Comparison(Wanted wanted) {
    this.wanted = wanted;
  }

  Wanted wanted() {
    return wanted;
  }

  /**
   * Whether text could still change the result. It never refuses a file, but beside somebody else
   * it says whether that one is alone. When the other one comes only after something that nobody
   * could tell, this isn't known, and the reason is {@link Why#OTHER_PERSON}.
   */
  boolean dependsOnText() {
    return weakest == null
        || weakest.compareTo(Compared.NOT_FOUND) > 0
        || isSomebodyElseThere && fitting.isEmpty() && !isInText;
  }

  void addText(Compared found) {
    isInText |= found == Compared.MATCHED;
    add(found);
  }

  void add(Compared found) {
    if (weakest == null || found.compareTo(weakest) < 0) {
      weakest = found;
    }
  }

  /**
   * Somebody whom a known form names as the one that it is about.
   *
   * @param name as it stands there. Empty without one
   * @param birth null unless it is a real day, written as this form does
   */
  void add(String name, LocalDate birth) {
    if (birth == null) {
      add(Compared.NOT_FOUND);
      return;
    }
    if (!birth.equals(wanted.birth())) {
      isSomebodyElseThere = true;
      return;
    }
    var one = PersonName.of(name);
    var clean = name.strip();
    if (one.isEmpty()
        || clean.codePointCount(0, clean.length()) > LONGEST_NAME
        || clean.codePoints().anyMatch(Words::isUnknown)
        || wanted.names().isEmpty()) {
      add(Compared.NOT_FOUND);
    } else if (wanted.whole().stream().anyMatch(one::isSame)) {
      add(Compared.MATCHED);
      keep(new Person(one, true));
    } else if (wanted.names().stream().anyMatch(one::sharesWord)) {
      add(Compared.DIFFERENT);
      keep(new Person(one, false));
    } else if (wanted.names().stream().noneMatch(one::sharesInitial)
        && wanted.names().stream().allMatch(one::canBeTold)) {
      isSomebodyElseThere = true;
    } else {
      add(Compared.NOT_FOUND);
    }
  }

  private void keep(Person person) {
    if (fitting.stream().anyMatch(before -> isOther(before, person))) {
      areSeveralThere = true;
    }
    if (fitting.size() < MOST_KEPT
        && fitting.stream()
            .noneMatch(before -> before.name().words().equals(person.name().words()))) {
      fitting.add(person);
    }
  }

  /** Twins have the same date of birth and the same surname. */
  private boolean isOther(Person one, Person other) {
    return !(one.isSame() && other.isSame())
        && !one.name().isPartOf(other.name())
        && !other.name().isPartOf(one.name())
        && !(isNear(one) && isNear(other));
  }

  /** Whether it can be one of the names of whom it must be, with more or less of it. */
  private boolean isNear(Person one) {
    return one.isSame()
        || wanted.names().stream()
            .anyMatch(name -> name.isPartOf(one.name()) || one.name().isPartOf(name));
  }

  /**
   * After everything was looked at, so that it doesn't depend on the order.
   *
   * @throws RefusedException for somebody else, or for several. Without the name of an inner file,
   *     which can name that person
   */
  Compared result() {
    if (areSeveralThere || isSomebodyElseThere && (isInText || !fitting.isEmpty())) {
      throw new RefusedException(Why.SEVERAL_PEOPLE);
    }
    if (isSomebodyElseThere) {
      throw new RefusedException(Why.OTHER_PERSON);
    }
    return weakest == null ? Compared.NOT_FOUND : weakest;
  }
}
