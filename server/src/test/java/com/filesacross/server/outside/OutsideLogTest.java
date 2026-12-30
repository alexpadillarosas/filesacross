package com.filesacross.server.outside;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.outside.EntryRefusedException;
import com.filesacross.core.outside.OutsideEntry.Kind;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.outside.OutsideStore;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.server.testing.OutsideFiles;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The log outside the database, which a restored backup is compared with (Story 3.8, F-06). */
@ServerTest
class OutsideLogTest {

  private static final String LATE =
      "ERROR The log outside the database is late: %d entries wait, the oldest for more than 15"
          + " minutes";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject OutsideLog log;
  @Inject OutsideStore folder;

  private final List<String> said = new ArrayList<>();
  private final Logger logger = Logger.getLogger(OutsideWork.class.getName());
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          said.add(
              line.getLevel()
                  + " "
                  + (line.getParameters() == null
                      ? line.getMessage()
                      : line.getMessage().formatted(line.getParameters())));
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  private Practice one;
  private Practice other;

  @BeforeEach
  void nothingInTheLog() {
    helper.startEmpty();
    var both = practices.add();
    one = both.one();
    other = both.other();
    helper.asAdministrator("TRUNCATE core.outside_entry");
    helper.asAdministrator("UPDATE core.outside_counter SET last_number = 0");
    logger.addHandler(recorder);
  }

  @AfterEach
  void asBefore() {
    logger.removeHandler(recorder);
    clock.runNormally();
  }

  private UUID add(Practice practice, Kind kind) {
    var subject = UUID.randomUUID();
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          log.add(connection, kind, subject, markOf(kind, subject));
          return null;
        });
    return subject;
  }

  /** Any other random ID would do. */
  private static UUID markOf(Kind kind, UUID subject) {
    return kind.name().startsWith("ADDRESS_")
        ? new UUID(1, subject.getLeastSignificantBits())
        : null;
  }

  private OutsideWork workWith(OutsideStore store) {
    return new OutsideWork(transactions, store, clock);
  }

  private static OutsideStore down() {
    return _ -> {
      throw new TemporarilyUnavailableException("invented");
    };
  }

  private String waiting() {
    return helper.asAdministrator("SELECT count(*) FROM core.outside_entry").getFirst();
  }

  /** Without the ID of the entry, which is new each time. */
  private static List<String> written() {
    return OutsideFiles.all().stream()
        .map(line -> line.replaceAll("^(1 \\S+ \\d+) \\S+ (.*)\n$", "$2"))
        .toList();
  }

  private String expected(Practice practice, Kind kind, UUID subject) {
    var mark = markOf(kind, subject);
    return "%s %s %s %s %s"
        .formatted(kind, practice.id(), subject, mark == null ? "-" : mark, clock.instant());
  }

  @Test
  void whatWaitsIsWrittenInItsOrderAndThenGone() {
    var expected = new ArrayList<String>();
    for (var kind : Kind.values()) {
      var practice = kind.ordinal() % 2 == 0 ? one : other;
      expected.add(expected(practice, kind, add(practice, kind)));
    }
    workWith(folder).runDue();
    assertThat(written()).isEqualTo(expected);
    var line = helper.asAdministrator("SELECT line_id FROM core.outside_counter").getFirst();
    assertThat(OutsideFiles.all().getFirst()).startsWith("1 " + line + " 1 ");
    assertThat(OutsideFiles.names().getLast()).startsWith("%012d-".formatted(expected.size()));
    assertThat(waiting()).isEqualTo("0");
    // Nothing is due, so nothing is written again.
    workWith(down()).runDue();
    assertThat(said).isEmpty();
  }

  /**
   * The database and the program on the server each have a list of their own. A kind that one of
   * them doesn't know would wait for ever.
   */
  @Test
  void everyListHasTheSameKinds() throws Exception {
    var kinds = Stream.of(Kind.values()).map(Enum::name).toList();
    assertThat(
            helper.asAdministrator(
                """
                SELECT (regexp_matches(pg_get_constraintdef(oid), '''([A-Z_]+)''::text', 'g'))[1]
                FROM pg_constraint WHERE conname = 'outside_entry_kind_check'\
                """))
        .containsExactlyInAnyOrderElementsOf(kinds);
    var program = Files.readString(Path.of("../infra/server/bin/log-one"));
    var list = program.lines().filter(line -> line.startsWith("about=")).toList();
    assertThat(list).hasSize(1);
    assertThat(Pattern.compile("[A-Z_]{2,}").matcher(list.getFirst()).results())
        .extracting(MatchResult::group)
        .containsExactlyInAnyOrderElementsOf(kinds);
  }

  /** The numbers go on without a gap, so whoever reads the log sees when one is missing. */
  @Test
  void aChangeThatDidNotHappenTakesNoNumber() {
    add(one, Kind.REQUEST_CLOSED);
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(one.id()),
                connection -> {
                  log.add(connection, Kind.REQUEST_CLOSED, UUID.randomUUID());
                  throw new IllegalStateException("invented");
                }))
        .hasMessage("invented");
    add(other, Kind.REQUEST_WITHDRAWN);
    assertThat(numbers()).containsExactly("1", "2");
  }

  @Test
  void twoPracticesAtTheSameMomentGetTwoNumbers() throws Exception {
    Callable<UUID> first = () -> add(one, Kind.REQUEST_WITHDRAWN);
    Callable<UUID> second = () -> add(other, Kind.REQUEST_WITHDRAWN);
    for (var added :
        helper.whileLocked("SELECT 1 FROM core.outside_counter FOR UPDATE", first, second)) {
      added.get();
    }
    assertThat(numbers()).containsExactly("1", "2");
  }

  private List<String> numbers() {
    return helper.asAdministrator("SELECT number FROM core.outside_entry ORDER BY number");
  }

  // LOG_DOWN

  /** Nothing is lost, and nothing newer is there before what is older. */
  @Test
  void whileTheStoreIsDownEverythingWaits() {
    var expected =
        List.of(
            expected(one, Kind.REQUEST_WITHDRAWN, add(one, Kind.REQUEST_WITHDRAWN)),
            expected(one, Kind.ADDRESS_STOPPED, add(one, Kind.ADDRESS_STOPPED)));
    var tried = new ArrayList<Long>();
    var isDown = new boolean[] {true};
    var work =
        workWith(entry -> {
          tried.add(entry.number());
          if (isDown[0]) {
            throw new TemporarilyUnavailableException("invented");
          }
          folder.add(entry);
        });
    work.runDue();
    // Each try can take long.
    work.runDue();
    assertThat(tried).containsExactly(1L);
    clock.forward(Duration.ofMinutes(1));
    work.runDue();
    assertThat(tried).containsExactly(1L, 1L);
    assertThat(waiting()).isEqualTo("2");
    isDown[0] = false;
    clock.forward(Duration.ofMinutes(1));
    work.runDue();
    assertThat(tried).containsExactly(1L, 1L, 1L, 2L);
    assertThat(written()).isEqualTo(expected);
    assertThat(waiting()).isEqualTo("0");
    assertThat(said).hasSize(2).allMatch(line -> line.startsWith("WARN"));
  }

  @Test
  void afterAQuarterOfAnHourSomebodyMustLook() {
    add(one, Kind.REQUEST_WITHDRAWN);
    add(other, Kind.REQUEST_WITHDRAWN);
    var work = workWith(down());
    for (var minute = 0; minute <= 15; minute++) {
      work.runDue();
      clock.forward(Duration.ofMinutes(1));
    }
    assertThat(errors()).isEmpty();
    work.runDue();
    assertThat(errors()).containsExactly(LATE.formatted(2));
    for (var minute = 0; minute < 15; minute++) {
      clock.forward(Duration.ofMinutes(1));
      work.runDue();
    }
    assertThat(errors()).containsExactly(LATE.formatted(2), LATE.formatted(2));
    // Nobody learns from it which practice or Request it was.
    assertThat(said).noneMatch(line -> line.contains(one.id().toString()));
  }

  private List<String> errors() {
    return said.stream().filter(line -> line.startsWith("ERROR")).toList();
  }

  /** Not an exception, so that nobody can write down what happened. */
  private static final class Stopped extends Error {
    private static final long serialVersionUID = 1L;
  }

  /** The entry is there and its row too. It is written again, and there is still only one. */
  @Test
  void aCrashAfterWritingLeavesOneEntry() {
    add(one, Kind.REQUEST_CLOSED);
    var stops =
        workWith(entry -> {
          folder.add(entry);
          throw new Stopped();
        });
    assertThatThrownBy(stops::runDue).isInstanceOf(Stopped.class);
    assertThat(waiting()).isEqualTo("1");
    var before = OutsideFiles.all();
    workWith(folder).runDue();
    assertThat(waiting()).isEqualTo("0");
    assertThat(OutsideFiles.all()).hasSize(1).isEqualTo(before);
  }

  @Test
  void aCrashBeforeWritingLosesNothing() {
    add(one, Kind.REQUEST_CLOSED);
    var stops =
        workWith(_ -> {
          throw new Stopped();
        });
    assertThatThrownBy(stops::runDue).isInstanceOf(Stopped.class);
    workWith(folder).runDue();
    assertThat(OutsideFiles.names()).hasSize(1);
    assertThat(waiting()).isEqualTo("0");
  }

  /** What is left of older lines comes first, the oldest line first, whatever the numbers are. */
  @Test
  void olderLinesAreWrittenFirst() {
    var expected = new ArrayList<String>();
    for (var number : List.of(8, 9, 1, 2)) {
      var subject = add(one, Kind.REQUEST_CLOSED);
      expected.add(expected(one, Kind.REQUEST_CLOSED, subject));
      helper.asAdministrator(
          """
          UPDATE core.outside_entry SET number = %d, line_id = '%s' WHERE subject_id = '%s'\
          """
              .formatted(
                  number,
                  // By its ID, the older one would come last.
                  number > 2
                      ? "ffffffff-0000-4000-8000-000000000001"
                      : "00000000-0000-4000-8000-000000000002",
                  subject));
      clock.forward(Duration.ofSeconds(1));
    }
    helper.asAdministrator("UPDATE core.outside_counter SET last_number = 0");
    expected.add(expected(other, Kind.REQUEST_CLOSED, add(other, Kind.REQUEST_CLOSED)));
    var written = new ArrayList<String>();
    workWith(entry -> written.add(entry.text().replaceAll("^(1 \\S+ \\d+) \\S+ ", ""))).runDue();
    assertThat(written).isEqualTo(expected);
  }

  /** The number comes at the very end, so whatever a transaction waits for keeps nobody back. */
  @Test
  void whoeverIsNotDoneKeepsNobodyBack() {
    transactions.run(
        PracticeScope.of(one.id()),
        connection -> {
          log.add(connection, Kind.REQUEST_CLOSED, UUID.randomUUID());
          CompletableFuture.runAsync(() -> add(other, Kind.REQUEST_WITHDRAWN))
              .orTimeout(10, TimeUnit.SECONDS)
              .join();
          return null;
        });
    assertThat(
            helper.asAdministrator(
                "SELECT number || ' ' || kind FROM core.outside_entry ORDER BY number"))
        .containsExactly("1 REQUEST_WITHDRAWN", "2 REQUEST_CLOSED");
  }

  private static final String REFUSED =
      "ERROR The log outside the database refuses the entry %s, and it stays in the database";

  private String idOf(UUID subject) {
    return helper
        .asAdministrator(
            "SELECT id FROM core.outside_entry WHERE subject_id = '%s'".formatted(subject))
        .getFirst();
  }

  /** It is said again and again, and keeps none of the others back. */
  @Test
  void anEntryThatIsRefusedForGoodStaysAndTheOthersGoOn() {
    var bad = add(one, Kind.REQUEST_CLOSED);
    var good = expected(other, Kind.REQUEST_WITHDRAWN, add(other, Kind.REQUEST_WITHDRAWN));
    var id = idOf(bad);
    var isTaken = new boolean[1];
    var work =
        workWith(entry -> {
          if (!isTaken[0] && entry.subject().equals(bad)) {
            throw new EntryRefusedException("invented");
          }
          folder.add(entry);
        });
    work.runDue();
    assertThat(written()).containsExactly(good);
    assertThat(idOf(bad)).isEqualTo(id);
    assertThat(errors()).containsExactly(REFUSED.formatted(id));
    for (var minute = 0; minute < 15; minute++) {
      assertThat(errors()).hasSize(1);
      clock.forward(Duration.ofMinutes(1));
      work.runDue();
    }
    // Not as late too: it doesn't wait for the store.
    assertThat(errors()).containsExactly(REFUSED.formatted(id), REFUSED.formatted(id));
    // A later program takes it.
    isTaken[0] = true;
    clock.forward(Duration.ofMinutes(15));
    work.runDue();
    assertThat(waiting()).isEqualTo("0");
    assertThat(errors()).hasSize(2);
  }

  /** A later release added it, and this one runs again. Nobody guesses what it means. */
  @Test
  void anUnknownKindIsRefusedToo() {
    var later = add(one, Kind.REQUEST_CLOSED);
    add(one, Kind.REQUEST_CLOSED);
    var id = idOf(later);
    var rule =
        helper
            .asAdministrator(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'outside_entry_kind_check'")
            .getFirst();
    helper.asAdministrator(
        "ALTER TABLE core.outside_entry DROP CONSTRAINT outside_entry_kind_check");
    try {
      helper.asAdministrator(
          "UPDATE core.outside_entry SET kind = 'INVENTED' WHERE id = '%s'".formatted(id));
      workWith(folder).runDue();
      assertThat(waiting()).isEqualTo("1");
      assertThat(OutsideFiles.names()).hasSize(1);
      assertThat(errors()).containsExactly(REFUSED.formatted(id));
    } finally {
      helper.asAdministrator("TRUNCATE core.outside_entry");
      helper.asAdministrator(
          "ALTER TABLE core.outside_entry ADD CONSTRAINT outside_entry_kind_check " + rule);
    }
  }

  /** When they are old, it says so once. */
  @Test
  void oneRunEndsAfterHalfAMinute() {
    for (var entry = 0; entry < 5; entry++) {
      add(one, Kind.REQUEST_CLOSED);
    }
    var work =
        workWith(entry -> {
          folder.add(entry);
          clock.forward(Duration.ofSeconds(10));
        });
    clock.forward(Duration.ofMinutes(16));
    work.runDue();
    assertThat(waiting()).isEqualTo("2");
    assertThat(errors()).containsExactly(LATE.formatted(2));
    work.runDue();
    assertThat(waiting()).isEqualTo("0");
    assertThat(errors()).hasSize(1);
  }

  @Test
  void aServerThatStopsBeginsNoOther() {
    add(one, Kind.REQUEST_CLOSED);
    add(one, Kind.REQUEST_CLOSED);
    var works = new OutsideWork[1];
    works[0] =
        workWith(entry -> {
          folder.add(entry);
          works[0].stop();
        });
    works[0].runDue();
    assertThat(waiting()).isEqualTo("1");
  }
}
