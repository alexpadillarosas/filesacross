package com.filesacross.transfers.filecheck;

import java.util.regex.Pattern;
import javax.xml.stream.XMLStreamReader;

/** Hears everything that stands in one XML, and finds the people that it is about. */
final class FormReader {

  /**
   * More than any name or date has, even with many spaces. The rest is never kept, and then none of
   * it counts.
   */
  private static final int MOST_KEPT = 2000;

  private static final Pattern SPACES = Pattern.compile("\\s+");

  private final Comparison comparison;

  /** How many elements are around this place. */
  private int depth;

  /** How many of them, from the outermost on, are the way to a person. */
  private int onTheWay;

  private KnownForm form;
  private boolean hasPerson;

  /** Of the person around this place. */
  private final StringBuilder name = new StringBuilder();

  private final StringBuilder birth = new StringBuilder();

  /** Which of the two this place belongs to, or null when it says nothing about a person. */
  private StringBuilder kept;

  /**
   * @param comparison null when nothing is compared
   */
  FormReader(Comparison comparison) {
    this.comparison = comparison;
  }

  void begin(XMLStreamReader reader) {
    if (comparison == null) {
      return;
    }
    depth++;
    if (depth == 1) {
      var version = reader.getAttributeValue(null, "version");
      form = KnownForm.of(nameOf(reader), version).orElse(null);
    }
    if (form == null) {
      return;
    }
    var person = form.person();
    if (onTheWay == depth - 1 && depth <= person.size()) {
      if (nameOf(reader).equals(person.get(depth - 1))) {
        onTheWay = depth;
        name.setLength(0);
        birth.setLength(0);
      }
    } else if (onTheWay == person.size() && depth == person.size() + 1) {
      var part = nameOf(reader);
      kept = part.equals(form.name()) ? name : part.equals(form.birth()) ? birth : null;
    }
    endWord();
  }

  private static String nameOf(XMLStreamReader reader) {
    var space = reader.getNamespaceURI();
    return space == null || space.isEmpty()
        ? reader.getLocalName()
        : "{" + space + "}" + reader.getLocalName();
  }

  void add(char[] from, int start, int length) {
    if (kept != null) {
      kept.append(from, start, Math.min(length, MOST_KEPT + 1 - kept.length()));
    }
  }

  void end() {
    if (comparison == null) {
      return;
    }
    if (form != null) {
      endWord();
      var person = form.person().size();
      if (depth == person + 1) {
        kept = null;
      }
      if (onTheWay == depth) {
        if (depth == person) {
          hasPerson = true;
          // What wasn't kept can say anything, so the rest of it says nothing.
          comparison.add(
              isTooLong(name) ? "" : tidy(name), isTooLong(birth) ? null : form.dayOf(tidy(birth)));
        }
        onTheWay--;
      }
    }
    depth--;
  }

  private static boolean isTooLong(StringBuilder text) {
    return text.length() > MOST_KEPT;
  }

  /** After the last element. */
  void finish() {
    if (comparison != null && !hasPerson) {
      comparison.add(Compared.NOT_FOUND);
    }
  }

  /** Two elements next to each other are two words, also without a space between them. */
  private void endWord() {
    if (kept != null && !kept.isEmpty() && !isTooLong(kept)) {
      kept.append(' ');
    }
  }

  private static String tidy(StringBuilder text) {
    return SPACES.matcher(text).replaceAll(" ").strip();
  }
}
