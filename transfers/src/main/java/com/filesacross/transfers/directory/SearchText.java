package com.filesacross.transfers.directory;

import com.filesacross.core.practices.PhoneNumber;
import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What somebody typed to find an entry, with the numbers apart from the rest. Each number can be a
 * part of a phone number, or of a name such as "Medical Centre 2000".
 *
 * @param rest without the numbers
 */
record SearchText(String rest, List<Number> numbers) {

  /**
   * @param dialled its digits, as they are dialled within Australia
   * @param parts the digits, as they stood between spaces and signs
   */
  record Number(String dialled, List<String> parts) {}

  /** Digits with only spaces and signs between them, and not a part of a word such as "1st". */
  private static final Pattern NUMBER =
      Pattern.compile(
          "(?<![\\p{L}\\p{N}+])\\+?(?:\\( *)?[0-9](?:[ ()./\\p{Pd}\u2212]*[0-9])*(?![\\p{L}\\p{N}])");

  private static final Pattern DIGITS = Pattern.compile("[0-9]+");

  /**
   * @param typed on one line, with single spaces
   */
  static SearchText of(String typed) {
    var plain = Normalizer.normalize(typed, Normalizer.Form.NFKC);
    var numbers =
        NUMBER
            .matcher(plain)
            .results()
            .map(found -> numberOf(found.group()))
            // Such as "+61", which every number can begin with.
            .filter(number -> DIGITS.matcher(number.dialled()).matches())
            .distinct()
            .toList();
    return new SearchText(NUMBER.matcher(plain).replaceAll(" "), numbers);
  }

  private static Number numberOf(String typed) {
    return new Number(
        PhoneNumber.dialled(typed),
        DIGITS.matcher(typed).results().map(part -> part.group()).distinct().toList());
  }

  long digits() {
    return numbers.stream().mapToLong(number -> number.dialled().length()).sum();
  }
}
