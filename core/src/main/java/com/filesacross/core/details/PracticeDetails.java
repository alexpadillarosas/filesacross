package com.filesacross.core.details;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.PracticeOverview.Details;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.Detail.OfPractice;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.history.PracticeChange;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.names.Pasted;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.Abn;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.Palette;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What a practice says about itself, seen and changed by its own Practice Admin. The gate has
 * already said that this is allowed. The Reply Inbox is in {@link ReplyInboxes}.
 */
@ApplicationScoped
public class PracticeDetails {

  /**
   * A form as it was typed. Each text can be null or blank, except the name, so that unfinished
   * work can be saved.
   *
   * @param version as the page showed it
   * @param keepsPalette when the page didn't know that a practice has one, so it said nothing
   * @param palette null when none is chosen
   */
  public record Typed(
      int version,
      String name,
      String phone,
      String software,
      String colour,
      AustralianState state,
      String timeZone,
      boolean keepsPalette,
      Palette palette) {}

  private final Transactions transactions;
  private final AccessCodes codes;
  private final Identities identities;
  private final History history;
  private final Clock clock;

  public PracticeDetails(
      Transactions transactions,
      AccessCodes codes,
      Identities identities,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.codes = codes;
    this.identities = identities;
    this.history = history;
    this.clock = clock;
  }

  /** Another practice doesn't exist for its people. */
  public Optional<PracticeOverview> find(PracticeScope own, UUID practice) {
    return transactions.run(own, connection -> read(connection, practice));
  }

  /** What {@link #changes} shows. */
  public static final Set<HistoryEvent> CHANGES =
      Set.of(
          HistoryEvent.PRACTICE_DETAILS_CHANGED,
          HistoryEvent.REPLY_INBOX_CHANGED,
          HistoryEvent.REPLY_INBOX_WITHDRAWN,
          HistoryEvent.REPLY_INBOX_CONFIRMED,
          HistoryEvent.CODE_SENT_AGAIN,
          HistoryEvent.PRACTICE_CHECKS_ENDED,
          HistoryEvent.PUBLIC_PAGE_SWITCHED_ON,
          HistoryEvent.PUBLIC_PAGE_SWITCHED_OFF,
          HistoryEvent.PUBLIC_PAGE_ADDRESS_ADDED);

  /** What was changed in the details, the Reply Inbox and the public page, and by whom. */
  public PracticeChange.Newest changes(PracticeScope own) {
    return transactions.run(own, connection -> History.changes(connection, CHANGES));
  }

  /** All of it is saved, or nothing when something is wrong. */
  public DetailsResult save(PracticeScope own, SignedIn who, UUID practice, Typed typed) {
    var wrong = new ArrayList<WrongDetail>();
    var name = TypedName.clean(typed.name());
    addWhen(TypedName.isMissing(name), wrong, WrongDetail.NAME_MISSING);
    addWhen(TypedName.isTooLong(name), wrong, WrongDetail.NAME_TOO_LONG);
    var phone = PhoneNumber.of(typed.phone());
    addWhen(phone.isEmpty() && !Pasted.isBlank(typed.phone()), wrong, WrongDetail.PHONE_WRONG);
    var software = TypedName.clean(typed.software());
    addWhen(TypedName.isTooLong(software), wrong, WrongDetail.SOFTWARE_TOO_LONG);
    var colour = Colour.of(typed.colour());
    addWhen(colour.isEmpty() && !Pasted.isBlank(typed.colour()), wrong, WrongDetail.COLOUR_WRONG);
    if (!wrong.isEmpty()) {
      return new DetailsResult.Wrong(List.copyOf(wrong));
    }
    var chosenZone = Pasted.isBlank(typed.timeZone()) ? null : typed.timeZone();
    if (chosenZone != null && !TimeZones.ALL.contains(chosenZone)) {
      return new DetailsResult.TimeZoneUnknown();
    }
    var timeZone =
        chosenZone == null && typed.state() != null ? typed.state().usualTimeZone() : chosenZone;
    return transactions.run(
        own,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.CHANGE_PRACTICE_DETAILS);
          var before = read(connection, practice);
          if (before.isEmpty()) {
            return new DetailsResult.NotFound();
          }
          var wanted =
              new Details(
                  name,
                  phone.map(PhoneNumber::digits).orElse(null),
                  software.isEmpty() ? null : software,
                  colour.map(Colour::value).orElse(null),
                  typed.state(),
                  timeZone,
                  typed.keepsPalette() ? before.get().details().palette() : typed.palette());
          // Saved already, by a try whose answer was lost or by somebody with the same idea.
          if (before.get().details().equals(wanted)) {
            return new DetailsResult.Done(before.get());
          }
          if (before.get().version() != typed.version()) {
            return new DetailsResult.ChangedMeanwhile();
          }
          if (changesIdentity(before.get().details(), wanted)) {
            identities.beforeChange(connection, who.actor(), practice);
          }
          store(connection, practice, wanted);
          history.record(
              connection,
              HistoryEvent.PRACTICE_DETAILS_CHANGED,
              who.actor(),
              practice,
              changes(before.get().details(), wanted));
          return new DetailsResult.Done(read(connection, practice).orElseThrow());
        });
  }

  /** Everything else can change without a new check. */
  private static boolean changesIdentity(Details before, Details after) {
    return !before.name().equals(after.name()) || !Objects.equals(before.phone(), after.phone());
  }

  private static void addWhen(boolean isWrong, List<WrongDetail> wrong, WrongDetail detail) {
    if (isWrong) {
      wrong.add(detail);
    }
  }

  private static void store(Connection connection, UUID practice, Details details)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.practice SET name = ?, phone = ?, software = ?, colour = ?, state = ?,
              time_zone = ?, palette = ?, details_version = details_version + 1
            WHERE id = ?\
            """)) {
      change.setString(1, details.name());
      change.setString(2, details.phone());
      change.setString(3, details.software());
      change.setString(4, details.colour());
      change.setString(5, nameOf(details.state()));
      change.setString(6, details.timeZone());
      change.setString(7, nameOf(details.palette()));
      change.setObject(8, practice);
      change.executeUpdate();
    }
  }

  private static Detail[] changes(Details before, Details after) {
    var changes = new ArrayList<Detail>();
    add(changes, OfPractice.NAME, before.name(), after.name());
    add(changes, OfPractice.PHONE, before.phone(), after.phone());
    add(changes, OfPractice.SOFTWARE, before.software(), after.software());
    add(changes, OfPractice.COLOUR, before.colour(), after.colour());
    add(changes, OfPractice.STATE, nameOf(before.state()), nameOf(after.state()));
    add(changes, OfPractice.TIME_ZONE, before.timeZone(), after.timeZone());
    add(changes, OfPractice.PALETTE, nameOf(before.palette()), nameOf(after.palette()));
    return changes.toArray(Detail[]::new);
  }

  private static void add(ArrayList<Detail> changes, OfPractice what, String before, String after) {
    if (!Objects.equals(before, after)) {
      changes.add(Detail.changed(what, before, after));
    }
  }

  private static String nameOf(Enum<?> value) {
    return value == null ? null : value.name();
  }

  /** For the practice of the transaction. Any other one is not there. */
  public Optional<PracticeOverview> read(Connection connection, UUID practice) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT abn, details_version, name, phone, software, colour, state, time_zone,
              palette
            FROM core.practice WHERE id = ?\
            """)) {
      question.setObject(1, practice);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var state = answer.getString(7);
        return Optional.of(
            new PracticeOverview(
                new Abn(answer.getString(1)),
                answer.getInt(2),
                new Details(
                    answer.getString(3),
                    answer.getString(4),
                    answer.getString(5),
                    answer.getString(6),
                    state == null ? null : AustralianState.valueOf(state),
                    answer.getString(8),
                    Palette.of(answer.getString(9))),
                InboxRows.inUse(connection),
                InboxRows.waiting(connection, codes),
                Identities.standing(connection)));
      }
    }
  }
}
