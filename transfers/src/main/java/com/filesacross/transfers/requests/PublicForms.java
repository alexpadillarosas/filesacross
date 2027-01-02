package com.filesacross.transfers.requests;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.gate.Action;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.names.Pasted;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.pages.PageSearches;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.PublicDirectory;
import com.filesacross.transfers.requests.WrongPublicForm.FormFault;
import com.filesacross.transfers.requests.WrongPublicForm.FormField;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The form that somebody fills in on the public page of a practice. It checks what was typed and
 * makes the text of the form with it. Nothing of that is stored, and nothing here looks whether the
 * practice knows the person, so no answer can say so.
 */
@ApplicationScoped
public class PublicForms {

  /** Stands for the Old Practices where only the rest is checked. */
  private static final List<UUID> ONE = List.of(new UUID(0, 0));

  private final PublicPages pages;
  private final PageSearches searches;
  private final FormWords words;
  private final Clock clock;

  public PublicForms(PublicPages pages, PageSearches searches, FormWords words, Clock clock) {
    this.pages = pages;
    this.searches = searches;
    this.words = words;
    this.clock = clock;
  }

  /**
   * An Old Practice. Each can be null.
   *
   * @param state only for one that was chosen in the search. Without it, the other two were typed,
   *     and nobody compares them with an entry
   */
  public record TypedPractice(String name, String suburb, AustralianState state) {}

  /**
   * All of the form, as somebody typed it. Each text can be null.
   *
   * @param form names it, the same as long as somebody fills it in
   * @param email of the Patient. Needed when the Patient signs
   * @param who the helper, or whoever signs for the Patient, whose email address is needed then
   */
  public record Typed(
      UUID form,
      String name,
      String dateOfBirth,
      String previousName,
      String email,
      String phone,
      WhoSigns.Typed who,
      List<TypedPractice> oldPractices) {}

  /** What an Old Practice became on the form. */
  public enum TakenAs {
    /** An entry of the Directory, with its state. */
    LISTED,
    /** Only words, also when somebody chose it but it can't be told any more which one it is. */
    TYPED
  }

  /** What became of it. */
  public sealed interface Answer {

    /**
     * @param isUnder18 whether the Patient is, on this day at the practice
     * @param takenAs for each Old Practice, in the same order
     * @param facts that the text says. They are the only thing that is ever stored of it, and only
     *     with a signature
     */
    record Ready(FormText text, boolean isUnder18, List<TakenAs> takenAs, FormFacts facts)
        implements Answer {}

    /**
     * @param wrong everything, in the order of the page
     */
    record Wrong(List<WrongPublicForm> wrong) implements Answer {}
  }

  /** Nothing when the page isn't open in this browser any more, or can't be used. */
  public Optional<Answer> check(
      PublicPages.Visit visit, String browser, Typed typed, InetAddress network) {
    return pages.withPlace(() -> {
      var canCompare = canCompare(visit, typed.oldPractices(), network);
      return pages.use(
          visit,
          browser,
          Action.CHECK_PUBLIC_FORM,
          connection -> check(connection, typed, canCompare));
    });
  }

  /**
   * Comparing an Old Practice says whether the Directory has it, so each one counts as a search.
   * Whoever had too many of those doesn't lose the form: all of them are then taken as typed.
   */
  boolean canCompare(
      PublicPages.Visit visit, List<TypedPractice> oldPractices, InetAddress network) {
    var chosen = oldPractices.stream().filter(one -> one.state() != null).count();
    // More never fit on a form, so they are refused before anything is compared.
    return chosen > 0
        && oldPractices.size() <= Setting.RECIPIENTS_PER_FORM.highest()
        && searches.count(visit.id(), network, (int) chosen);
  }

  /**
   * The name of whoever signs, without asking the Directory. Nothing when something is wrong in
   * what the form says about people.
   */
  Optional<String> signer(Connection connection, Typed typed) throws SQLException {
    var wrong = new ArrayList<WrongPublicForm>();
    var patient = patient(connection, typed, TimeZones.today(connection, clock.instant()), wrong);
    var who = who(connection, typed.who(), wrong);
    if (!wrong.isEmpty() || patient == null || who == null) {
      return Optional.empty();
    }
    return Optional.of(who instanceof WhoSigns.SomeoneElse other ? other.name() : patient.name());
  }

  /**
   * In the transaction of whoever needs it, with the page open there.
   *
   * @param canCompare from {@link #canCompare}, which was asked before
   */
  Answer check(Connection connection, Typed typed, boolean canCompare) throws SQLException {
    var today = TimeZones.today(connection, clock.instant());
    var wrong = new ArrayList<WrongPublicForm>();
    var patient = patient(connection, typed, today, wrong);
    var who = who(connection, typed.who(), wrong);
    var oldPractices = oldPractices(connection, typed, canCompare, wrong);
    if (!wrong.isEmpty()) {
      wrong.sort(
          Comparator.comparing((WrongPublicForm one) -> one.field())
              .thenComparing(one -> one.place() == null ? 0 : one.place()));
      return new Answer.Wrong(List.copyOf(wrong));
    }
    if (patient == null || who == null) {
      throw new IllegalStateException("Something is wrong in the form, and nothing says what");
    }
    // The page can be used, so the practice was checked once.
    var practice = Identities.standing(connection).lastChecked().identity();
    var isUnder18 = Age.isUnder18(patient.dateOfBirth(), today);
    var facts =
        new FormFacts(patient, practice.name(), practice.phone(), oldPractices, who, isUnder18);
    return new Answer.Ready(
        words.with(facts),
        isUnder18,
        oldPractices.stream().map(one -> one.isTyped() ? TakenAs.TYPED : TakenAs.LISTED).toList(),
        facts);
  }

  /** Or null when something is wrong. */
  private static PatientDetails patient(
      Connection connection, Typed typed, LocalDate today, List<WrongPublicForm> wrong)
      throws SQLException {
    var isForSomeoneElse = typed.who().signer() != null;
    var checked =
        PatientDetails.check(
            connection,
            new PatientDetails.Typed(
                typed.name(),
                typed.dateOfBirth(),
                typed.previousName(),
                typed.email(),
                typed.phone(),
                isForSomeoneElse,
                null),
            ONE,
            today,
            ONE.size(),
            null);
    for (var one : checked.wrong()) {
      switch (one) {
        // Both are checked below, like every other name here.
        case NAME_MISSING, NAME_TOO_LONG, PREVIOUS_NAME_TOO_LONG -> {}
        case DATE_OF_BIRTH_MISSING -> add(wrong, FormField.DATE_OF_BIRTH, FormFault.MISSING);
        case DATE_OF_BIRTH_WRONG -> add(wrong, FormField.DATE_OF_BIRTH, FormFault.WRONG);
        case DATE_OF_BIRTH_IN_FUTURE -> add(wrong, FormField.DATE_OF_BIRTH, FormFault.IN_FUTURE);
        case EMAIL_WRONG -> add(wrong, FormField.EMAIL, FormFault.WRONG);
        case PHONE_WRONG -> add(wrong, FormField.PHONE, FormFault.WRONG);
        case CONTACT_MISSING -> {
          if (isForSomeoneElse) {
            add(wrong, FormField.CONTACT, FormFault.MISSING);
          }
        }
        case OLD_PRACTICE_MISSING,
            OLD_PRACTICE_TWICE,
            TOO_MANY_OLD_PRACTICES,
            APPOINTMENT_WRONG,
            APPOINTMENT_TOO_FAR ->
            throw new IllegalStateException("Nobody typed that here");
      }
    }
    addName(connection, typed.name(), FormField.NAME, wrong);
    // Only signs, such as "-", say that there is none. But nobody needs so many of them.
    if (!TypedName.isMissing(TypedName.clean(typed.previousName()))) {
      addName(connection, typed.previousName(), FormField.PREVIOUS_NAME, wrong);
    } else if (checked.wrong().contains(WrongRequest.PREVIOUS_NAME_TOO_LONG)) {
      add(wrong, FormField.PREVIOUS_NAME, FormFault.TOO_LONG);
    }
    if (!isForSomeoneElse && Pasted.isBlank(typed.email())) {
      add(wrong, FormField.EMAIL, FormFault.MISSING);
    }
    return checked.patient();
  }

  /** Or null when something is wrong. */
  private static WhoSigns who(
      Connection connection, WhoSigns.Typed typed, List<WrongPublicForm> wrong)
      throws SQLException {
    var checked = WhoSigns.check(connection, typed);
    for (var one : checked.wrong()) {
      switch (one) {
        // All names and words are checked below.
        case HELPER_MISSING,
            HELPER_TOO_LONG,
            HELPER_LIKE_NUMBER,
            HELPER_OTHER_SIGNS,
            NAME_MISSING,
            NAME_TOO_LONG,
            NAME_LIKE_NUMBER,
            NAME_OTHER_SIGNS,
            AUTHORITY_WORDS_MISSING,
            AUTHORITY_WORDS_TOO_LONG,
            AUTHORITY_WORDS_LIKE_NUMBER -> {}
        case EMAIL_WRONG -> add(wrong, FormField.SIGNER_EMAIL, FormFault.WRONG);
        case PHONE_WRONG -> add(wrong, FormField.SIGNER_PHONE, FormFault.WRONG);
        // The email address is needed in any case, which is said below.
        case CONTACT_MISSING -> {}
        case AUTHORITY_MISSING -> add(wrong, FormField.AUTHORITY, FormFault.MISSING);
      }
    }
    if (typed.signer() != null) {
      addName(connection, typed.signer().name(), FormField.SIGNER_NAME, wrong);
      if (Pasted.isBlank(typed.signer().email())) {
        add(wrong, FormField.SIGNER_EMAIL, FormFault.MISSING);
      }
      if (typed.signer().authority() == Authority.OTHER) {
        addName(connection, typed.signer().words(), FormField.AUTHORITY_WORDS, wrong);
      }
    } else if (typed.helper() != null) {
      addName(connection, typed.helper(), FormField.HELPER, wrong);
    }
    return checked.who();
  }

  private static List<NamedPractice> oldPractices(
      Connection connection, Typed typed, boolean canCompare, List<WrongPublicForm> wrong)
      throws SQLException {
    var all = typed.oldPractices();
    if (all.isEmpty()) {
      add(wrong, FormField.OLD_PRACTICES, FormFault.MISSING);
      return List.of();
    }
    // Before anything is compared, because anybody can send as many as fit into a request.
    if (all.size() > SettingValues.count(connection, Setting.RECIPIENTS_PER_FORM)) {
      add(wrong, FormField.OLD_PRACTICES, FormFault.TOO_MANY);
      return List.of();
    }
    var named = new ArrayList<NamedPractice>();
    var seen = new HashSet<String>();
    for (var place = 0; place < all.size(); place++) {
      var one = oldPractice(connection, typed.form(), all.get(place), canCompare, place, wrong);
      if (one == null) {
        continue;
      }
      var words =
          one.state() == null
              ? Directory.wordsOf(connection, one.name())
                  + ", "
                  + Directory.wordsOf(connection, one.suburb())
              : one.id().toString();
      if (!seen.add(words)) {
        wrong.add(new WrongPublicForm(FormField.OLD_PRACTICE, FormFault.TWICE, place));
      }
      named.add(one);
    }
    return List.copyOf(named);
  }

  /** Or null when something is wrong. */
  private static NamedPractice oldPractice(
      Connection connection,
      UUID form,
      TypedPractice typed,
      boolean canCompare,
      int place,
      List<WrongPublicForm> wrong)
      throws SQLException {
    var name = TypedName.clean(typed.name());
    var suburb = TypedName.clean(typed.suburb());
    if (canCompare
        && typed.state() != null
        && !TypedName.isTooLong(name)
        && !TypedName.isTooLong(suburb)) {
      var found = PublicDirectory.named(connection, name, suburb, typed.state());
      if (found.entry().isPresent()) {
        return NamedPractice.of(found.entry().get());
      }
      if (found.isPublic()) {
        // More than one has these words, so they stay words. Staff find out which one it is.
        return NamedPractice.typed(form, place, name, suburb);
      }
    }
    var wrongName = StrangersName.faultIn(connection, name);
    var wrongSuburb = StrangersName.faultIn(connection, suburb);
    wrongName.ifPresent(
        fault -> wrong.add(new WrongPublicForm(FormField.OLD_PRACTICE_NAME, fault, place)));
    wrongSuburb.ifPresent(
        fault -> wrong.add(new WrongPublicForm(FormField.OLD_PRACTICE_SUBURB, fault, place)));
    return wrongName.isPresent() || wrongSuburb.isPresent()
        ? null
        : NamedPractice.typed(form, place, name, suburb);
  }

  private static void addName(
      Connection connection, String typed, FormField field, List<WrongPublicForm> wrong)
      throws SQLException {
    StrangersName.faultIn(connection, TypedName.clean(typed))
        .ifPresent(fault -> add(wrong, field, fault));
  }

  private static void add(List<WrongPublicForm> wrong, FormField field, FormFault fault) {
    wrong.add(WrongPublicForm.of(field, fault));
  }
}
