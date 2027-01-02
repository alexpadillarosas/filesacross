package com.filesacross.core.pages;

import static java.util.stream.Collectors.toUnmodifiableSet;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Addresses that no practice gets, because people could take its page for one of ours or of a
 * public body. They are compared as {@link PublicPageAddress#likeness} does.
 */
final class ReservedAddresses {

  /** Nowhere in an address, whatever stands around them. */
  private static final Set<String> OUR_NAMES = likenesses(List.of("filesacross", "docsharevault"));

  /** What pages like ours are called, as whole words, also when one is written as several. */
  private static final List<String> OUR_PAGES =
      List.of(
          "account",
          "admin",
          "api",
          "help",
          "login",
          "privacy",
          "secure",
          "security",
          "signin",
          "support");

  /** No run of parts that is longer can begin and end with a letter of such a word. */
  private static final int MOST_PARTS = 30;

  private final Set<String> wholeWords;
  private final Set<String> insideWords;
  private final Set<String> startsOfWords;

  ReservedAddresses(PublicBodies bodies) {
    insideWords = likenesses(bodies.insideWords());
    startsOfWords = likenesses(bodies.atTheStartOfWords());
    wholeWords =
        likenesses(
            Stream.of(
                    OUR_PAGES,
                    bodies.insideWords(),
                    bodies.atTheStartOfWords(),
                    bodies.wholeWords())
                .flatMap(Collection::stream)
                .toList());
  }

  /**
   * What is left without the reserved parts, as parts again.
   *
   * @param parts those between the hyphens
   */
  List<String> without(List<String> parts) {
    for (var first = 0; first < parts.size(); first++) {
      for (var end = first + 1; end <= Math.min(parts.size(), first + MOST_PARTS); end++) {
        if (isReserved(parts.subList(first, end))) {
          return without(
              Stream.concat(
                      parts.subList(0, first).stream(), parts.subList(end, parts.size()).stream())
                  .toList());
        }
      }
    }
    return parts;
  }

  boolean isIn(String address) {
    var parts = Arrays.asList(address.split("-"));
    return without(parts).size() < parts.size();
  }

  /** Exactly these parts together, not only some of them. */
  private boolean isReserved(List<String> parts) {
    var likeness = PublicPageAddress.likeness(String.join("-", parts));
    return wholeWords.contains(likeness)
        || OUR_NAMES.stream().anyMatch(likeness::contains)
        || parts.size() == 1
            && (insideWords.stream().anyMatch(likeness::contains)
                || startsOfWords.stream().anyMatch(likeness::startsWith));
  }

  private static Set<String> likenesses(Collection<String> words) {
    return words.stream().map(PublicPageAddress::likeness).collect(toUnmodifiableSet());
  }
}
