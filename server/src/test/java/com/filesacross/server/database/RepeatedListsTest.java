package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.Template;
import com.filesacross.core.files.LateAlert;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A migration that adds a kind to a list must write the whole list again. When two stories do that
 * at the same time, the later one can take a kind of the other one out again, and Git shows no
 * conflict.
 */
@ServerTest
class RepeatedListsTest {

  private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
  private static final Pattern NAME = Pattern.compile("CONSTRAINT\\s+(\\w+)\\s+CHECK\\s*\\(");
  private static final Pattern WORD = Pattern.compile("'([A-Z][A-Z0-9_]+)'");

  /**
   * Words that a later migration took out on purpose, as "constraint word", each with its reason.
   */
  private static final Set<String> TAKEN_OUT =
      // This rule isn't a list. Since V37 it names the states that it isn't about.
      Set.of("incoming_file_finished_check SCANNING");

  @Inject SignInHelper helper;

  /** Every word of each list, with the last migration that had it. */
  private static Map<String, Map<String, String>> everSaid() throws IOException {
    var said = new TreeMap<String, Map<String, String>>();
    for (var file : migrations()) {
      var sql = Files.readString(file).replaceAll("--[^\n]*", "");
      var found = NAME.matcher(sql);
      while (found.find()) {
        var words = said.computeIfAbsent(found.group(1), _ -> new TreeMap<>());
        WORD.matcher(sql.substring(found.end(), endOf(sql, found.end())))
            .results()
            .forEach(word -> words.put(word.group(1), file.getFileName().toString()));
      }
    }
    return said;
  }

  private static List<Path> migrations() throws IOException {
    try (var files = Files.list(MIGRATIONS)) {
      return files
          .filter(file -> file.getFileName().toString().matches("V\\d+__.*\\.sql"))
          .sorted(
              Comparator.comparingInt(file ->
                  Integer.parseInt(
                      file.getFileName().toString().replaceAll("^V(\\d+)__.*$", "$1"))))
          .toList();
    }
  }

  /** Where the bracket closes that is open at this place. */
  private static int endOf(String sql, int from) {
    var open = 1;
    for (var place = from; place < sql.length(); place++) {
      open += sql.charAt(place) == '(' ? 1 : sql.charAt(place) == ')' ? -1 : 0;
      if (open == 0) {
        return place;
      }
    }
    throw new AssertionError("A bracket isn't closed");
  }

  @Test
  void noMigrationTakesOutWhatAnEarlierOneAllowed() throws IOException {
    var now = new TreeMap<String, Set<String>>();
    for (var line :
        helper.asAdministrator(
            """
            SELECT conname || ' ' || regexp_replace(pg_get_constraintdef(oid), '\\s+', ' ', 'g')
            FROM pg_constraint WHERE contype = 'c' AND connamespace IN (
              SELECT oid FROM pg_namespace WHERE nspname IN ('core', 'transfers'))\
            """)) {
      now.put(line.split(" ", 2)[0], words(line));
    }
    var missing = new ArrayList<String>();
    everSaid()
        .forEach((constraint, words) -> {
          // A rule that is gone as a whole was taken away on purpose.
          var said = now.get(constraint);
          if (said != null) {
            words.forEach((word, file) -> {
              if (!said.contains(word) && !TAKEN_OUT.contains(constraint + " " + word)) {
                missing.add(constraint + " " + word + ", last in " + file);
              }
            });
          }
        });

    assertThat(missing).isEmpty();
    // The search itself works.
    assertThat(now.get("outside_entry_kind_check")).contains("REQUEST_REOPENED");
    assertThat(everSaid().get("outside_entry_kind_check")).containsKey("REQUEST_REOPENED");
  }

  private static Set<String> words(String definition) {
    return new TreeSet<>(WORD.matcher(definition).results().map(found -> found.group(1)).toList());
  }

  record Listed(String constraint, List<String> kinds) {
    static Listed of(String constraint, Enum<?>... kinds) {
      return new Listed(constraint, Stream.of(kinds).map(Enum::name).toList());
    }
  }

  static Stream<Listed> lists() {
    return Stream.of(
        Listed.of("email_template_check", Template.values()),
        Listed.of("outside_entry_kind_check", OutsideEntry.Kind.values()),
        Listed.of("scan_alert_kind_check", LateAlert.Kind.values()));
  }

  @ParameterizedTest
  @MethodSource("lists")
  void theDatabaseKnowsExactlyWhatTheProgramKnows(Listed list) {
    assertThat(
            words(
                helper
                    .asAdministrator(
                        "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = '%s'"
                            .formatted(list.constraint()))
                    .getFirst()))
        .containsExactlyInAnyOrderElementsOf(list.kinds());
  }
}
