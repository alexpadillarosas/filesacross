package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.files.Compared;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.names.TypedName;
import com.filesacross.server.testing.ServerTest;
import jakarta.inject.Inject;
import java.lang.invoke.MethodHandles;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * The check of files has no database, so it has the rules of transfers.words_of once more (Story
 * 4.4). Both must see the same words in a name, or a right file is refused.
 */
@ServerTest
class SameWordsTest {

  private static final List<String> NAMES =
      List.of(
          "Zo\u00eb \u00c5ngstr\u00f6m",
          "Zoe\u0308 A\u030angstro\u0308m",
          "S\u00f8ren \u0141ukasz \u0110or\u0111i\u0107",
          "O'Brien, Anne-Marie",
          "O\u2019Brien \u2013 Anne\u2011Marie",
          "D`Arcy \u00b4x",
          "Nguy\u1ec5n Th\u1ecb",
          "\u0130lker I\u015f\u0131k",
          "Stra\u00dfe STRASSE \u1e9e",
          "\u738b\u5c0f\u660e",
          "\u0410\u043d\u043d\u0430 \u0419\u043e\u0444",
          "\u039d\u03af\u03ba\u03bf\u03c2 \u039d\u0399\u039a\u039f\u03a3",
          "\u0645\u062d\u0645\u062f \u0639\u0644\u064a",
          "\u05d3\u05d5\u05d3",
          "\uff3a\uff45\uff42 \ufb01nn \u2167 \u00b2",
          "Zebedee\u200b Quill\u00adfeather",
          "Jr. (Zeb) 3rd",
          "\u0967\u0968 \u0661",
          "\u0939\u093f\u0928\u094d\u0926\u0940",
          "--",
          " a  b ");

  @Inject DataSource database;

  @Test
  void aNameHasTheSameWordsInBothPlaces() throws Exception {
    assertSame(NAMES);
  }

  /** Each sign of the first 65,536 inside a name, so that none is forgotten. */
  @Test
  void eachSignIsTheSameInBothPlaces() throws Exception {
    var names = new ArrayList<String>();
    for (var sign = 1; sign <= 0xffff; sign++) {
      if (Character.isDefined(sign) && !Character.isSurrogate((char) sign)) {
        names.add("Ab" + (char) sign + "cd");
      }
    }
    assertSame(names);
  }

  /**
   * The signs that somebody can type for an apostrophe and that are letters, or the end of a word,
   * in the database. Names are stored there as it made them, so it stays as it is (Story 4.4).
   */
  private static final String APOSTROPHES =
      "[\u2018\u201b\u2032\u02b9-\u02bf\u02c8\u02ca\u02cb\u02ee\ua78b\ua78c]";

  /** A file isn't refused because its program wrote another sign than whoever typed the name. */
  @Test
  void onlySomeApostrophesDiffer() throws Exception {
    var names = new ArrayList<String>();
    for (var sign = 1; sign <= 0xffff; sign++) {
      if (String.valueOf((char) sign).matches(APOSTROPHES)) {
        names.add("Fa" + (char) sign + "asavalu");
      }
    }
    assertThat(names).hasSize(16);
    var program = ofProgram();
    assertThat(names).allMatch(name -> program.apply(name).equals("faasavalu"));
    assertThat(ofDatabase(names)).doesNotContain("faasavalu");
  }

  /** What the program says travels as a word, and the server reads it with a list of its own. */
  @Test
  void bothSidesKnowTheSameResultsAndReasons() throws Exception {
    assertThat(wordsOf("Compared"))
        .containsExactlyInAnyOrderElementsOf(Stream.of(Compared.values()).map(Enum::name).toList());
    assertThat(wordsOf("Why"))
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(RefusedWhy.values())
                .filter(RefusedWhy::isOfOurCheck)
                .map(Enum::name)
                .toList());
  }

  private static List<String> wordsOf(String list) throws ClassNotFoundException {
    return Stream.of(
            Class.forName("com.filesacross.transfers.filecheck." + list).getEnumConstants())
        .map(word -> ((Enum<?>) word).name())
        .toList();
  }

  /** Some signs are made of such an apostrophe and something else, or of several of them. */
  private static String withOneApostrophe(String name) {
    return name.codePoints()
        .mapToObj(Character::toString)
        .map(sign -> {
          var parts = Normalizer.normalize(sign, Normalizer.Form.NFKD);
          var same = parts.replaceAll(APOSTROPHES, "'");
          return same.equals(parts) ? sign : same;
        })
        .collect(Collectors.joining());
  }

  private void assertSame(List<String> typed) throws Exception {
    // As they are stored: what nobody can see goes before.
    var clean = typed.stream().map(SameWordsTest::withOneApostrophe).map(TypedName::clean).toList();
    var ofDatabase = ofDatabase(clean);
    var ofProgram = ofProgram();
    var different = new ArrayList<String>();
    for (var at = 0; at < clean.size(); at++) {
      var words = ofProgram.apply(typed.get(at));
      if (!words.equals(ofDatabase.get(at))) {
        different.add(
            "%s: %s, and in the database %s"
                .formatted(
                    typed.get(at).codePoints().mapToObj(Integer::toHexString).toList(),
                    words,
                    ofDatabase.get(at)));
      }
    }
    assertThat(different).isEmpty();
  }

  private List<String> ofDatabase(List<String> names) throws SQLException {
    try (var connection = database.getConnection();
        var question =
            connection.prepareStatement(
                """
                SELECT transfers.words_of(name) FROM unnest(?) WITH ORDINALITY one (name, place)
                ORDER BY place\
                """)) {
      question.setArray(1, connection.createArrayOf("text", names.toArray()));
      try (var answer = question.executeQuery()) {
        var words = new ArrayList<String>();
        while (answer.next()) {
          words.add(answer.getString(1));
        }
        return words;
      }
    }
  }

  /** Nothing of the server may use that program, so it is reached in this way only here. */
  private static UnaryOperator<String> ofProgram() throws ReflectiveOperationException {
    var words = Class.forName("com.filesacross.transfers.filecheck.Words");
    var of = words.getDeclaredMethod("of", String.class);
    of.setAccessible(true);
    var handle = MethodHandles.lookup().unreflect(of);
    return name -> {
      try {
        return (String) handle.invoke(name);
      } catch (Throwable e) {
        throw new IllegalStateException(e);
      }
    };
  }
}
