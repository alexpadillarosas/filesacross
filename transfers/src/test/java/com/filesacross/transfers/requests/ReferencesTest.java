package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class ReferencesTest {

  /** The page has the same list for its own rule, in reference.test.ts. */
  private static List<String> cases(String kind) throws IOException {
    var all = new Properties();
    try (var file = ReferencesTest.class.getResourceAsStream("/references.properties")) {
      all.load(file);
    }
    var cases =
        all.stringPropertyNames().stream()
            .filter(name -> name.startsWith(kind))
            .map(all::getProperty)
            .toList();
    assertThat(cases).hasSizeGreaterThan(10);
    return cases;
  }

  @Test
  void readsWhatSomebodyTypesOrPastes() throws IOException {
    assertThat(cases("right"))
        .allSatisfy(typed -> assertThat(References.read(typed)).contains("7KQ-4TX"));
  }

  /** Nothing is guessed, also not from letters that only look alike. */
  @Test
  void whatIsNoReferenceIsNone() throws IOException {
    assertThat(cases("wrong")).allSatisfy(typed -> assertThat(References.read(typed)).isEmpty());
    assertThat(References.read(null)).isEmpty();
  }

  /** Nor any other sign that is easily taken for another one. */
  @Test
  void newOnesHaveNothingThatIsEasilyConfused() {
    var references = new References();
    var used = new HashSet<Integer>();
    for (var time = 0; time < 2000; time++) {
      var next = references.next();
      assertThat(References.read(next.toLowerCase(Locale.ROOT).replace("-", ""))).contains(next);
      next.chars().forEach(used::add);
    }
    assertThat(used).hasSize(26).doesNotContain((int) '0', (int) 'O', (int) '1', (int) 'I');
  }
}
