package com.filesacross.core.email;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;

/**
 * What the Super Admin changes in the words of the emails (G-25). Every version stays, and a new
 * one is added even when an earlier one comes back. The gate has already said that this is allowed.
 */
@ApplicationScoped
public class EmailWords {

  /**
   * @param text null for the standard words
   * @param seenVersion that the page showed
   */
  public record Wanted(Template template, EmailText text, int seenVersion) {}

  /**
   * @param versions the newest first
   * @param isMoreLeft whether there are older ones, which the page doesn't show
   */
  public record Earlier(List<EarlierWords> versions, boolean isMoreLeft) {}

  /** Versions on the page. */
  private static final int SHOWN = 50;

  private final Transactions transactions;
  private final Instance<ModuleEmails> modules;
  private final Links links;
  private final History history;
  private final Clock clock;

  public EmailWords(
      Transactions transactions,
      @Any Instance<ModuleEmails> modules,
      Links links,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.modules = modules;
    this.links = links;
    this.history = history;
    this.clock = clock;
  }

  /** Of every kind of email that there is. */
  public List<ShownWords> all() {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var all = new ArrayList<ShownWords>();
          for (var template : Template.values()) {
            all.add(shown(template, Wordings.newest(connection, template)));
          }
          return all;
        });
  }

  private ShownWords shown(Template template, Wordings.Newest newest) {
    var words = wordsOf(template);
    var standard = words.text(template);
    var doesFit = newest.text() == null || WordsCheck.of(template, words, newest.text()).isEmpty();
    var isStandard = newest.text() == null || !doesFit;
    return new ShownWords(
        template,
        newest.version(),
        isStandard ? standard : newest.text(),
        isStandard,
        doesFit,
        standard,
        template.fields().stream().sorted().toList(),
        words.sentences(template));
  }

  private Letter.Words wordsOf(Template template) {
    return modules.stream()
        .filter(module -> module.isFor(template))
        .findFirst()
        .map(ModuleEmails::words)
        .orElse(Letter.OURS);
  }

  /** Saves nothing. */
  public WordsResult preview(Template template, String subject, String body) {
    var text = EmailText.cleaned(subject, body);
    var wrong = WordsCheck.of(template, wordsOf(template), text);
    if (!wrong.isEmpty()) {
      return new WordsResult.Wrong(wrong);
    }
    var values = new EnumMap<Field, String>(Field.class);
    template.fields().stream()
        .filter(field -> !field.isSecret())
        .forEach(field -> values.put(field, exampleOf(template, field)));
    var letter = Wordings.example(template, values, text);
    var secret = template.secret();
    return new WordsResult.Preview(
        letter.subject(),
        secret == null
            ? letter.body()
            : Letter.withSecret(template, letter.body(), exampleOf(template, secret)));
  }

  /** Nobody's. The links open nothing. */
  private String exampleOf(Template template, Field field) {
    return switch (field) {
      case ROLE -> Letter.role(Role.STAFF);
      case PRACTICE_NAME -> "Example Practice";
      case BUSINESS_NAME -> "Example Business";
      case PHONE -> "(02) 5550 1234";
      case URGENT, USB, SO_FAR, BLOCKED_FILES, UNTIL, ARRIVED_BEFORE, WHICH, UNUSED_FILES ->
          modules.stream()
              .filter(module -> module.isFor(template))
              .findFirst()
              .map(module -> module.wordsOf(field))
              .orElse("");
      case RESET_BY -> Letter.resetBy(Role.PRACTICE_ADMIN);
      case HELP -> Letter.help(Role.STAFF);
      case SENT_AT, CONFIRMED_AT ->
          Letter.moment(Instant.parse("2027-02-28T02:05:00Z"), ZoneId.of("Australia/Sydney"));
      case NUMBER_OF_FILES -> "3";
      case DAYS -> Letter.days(7);
      case HOURS -> Letter.hours(24);
      case MINUTES -> Letter.minutes(20);
      case FILE -> "00000000-0000-7000-8000-000000000000";
      case LATE_FILES ->
          "3 uploaded files wait for the virus scanner, which gives no result. Until they are"
              + " checked, nobody can open them. FilesAcross asks again by itself, but not without an"
              + " end.";
      case REFERENCE -> "7KQ-4TX";
      case DATE -> Letter.date(LocalDate.of(2027, 2, 28));
      case LINK ->
          template == Template.SIGN_IN_RESET
              ? links.toSetUpAgain("example")
              : links.toJoin("example");
      case UPLOAD_LINK -> links.toUpload("example");
      case FORM_LINK -> links.toForm("example");
      case CODE -> template == Template.UPLOAD_CODE ? "012 345" : "012345";
    };
  }

  public WordsResult save(SignedIn superAdmin, Wanted wanted) {
    var template = wanted.template();
    var words = wordsOf(template);
    var typed =
        wanted.text() == null
            ? null
            : EmailText.cleaned(wanted.text().subject(), wanted.text().body());
    if (typed != null) {
      var wrong = WordsCheck.of(template, words, typed);
      if (!wrong.isEmpty()) {
        return new WordsResult.Wrong(wrong);
      }
    }
    // A later release can change the standard words, and then these follow.
    var text = words.text(template).equals(typed) ? null : typed;
    return LimitedTime.run(
        transactions,
        PracticeScope.PLATFORM,
        "The words of an email",
        connection -> save(connection, superAdmin, template, text, wanted.seenVersion()));
  }

  private WordsResult save(
      Connection connection, SignedIn who, Template template, EmailText text, int seenVersion)
      throws SQLException {
    hold(connection);
    PracticeLock.check(connection, clock, who, Action.CHANGE_EMAIL_WORDS);
    var newest = Wordings.newest(connection, template);
    if (Objects.equals(newest.text(), text)) {
      // By a try whose answer was lost, or by somebody with the same idea.
      return new WordsResult.Saved(shown(template, newest));
    }
    if (newest.version() != seenVersion) {
      return new WordsResult.ChangedMeanwhile();
    }
    var next = new Wordings.Newest(newest.version() + 1, text);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setString(1, template.name());
      change.setInt(2, next.version());
      change.setString(3, text == null ? null : text.subject());
      change.setString(4, text == null ? null : text.body());
      change.setObject(5, who.person());
      change.setObject(6, clock.instant().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    history.record(
        connection,
        HistoryEvent.EMAIL_WORDS_CHANGED,
        Actor.person(who.person()),
        null,
        Detail.of(Detail.Name.TEMPLATE, template),
        Detail.of(Detail.Name.VERSION, next.version()));
    return new WordsResult.Saved(shown(template, next));
  }

  private static void hold(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext('filesacross email words'))")) {
      question.execute();
    }
  }

  public Earlier earlier(Template template) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT w.version, w.made_at, coalesce(p.name, p.email), w.subject, w.body FROM core.email_wording w
                    LEFT JOIN core.person p ON p.id = w.made_by
                  WHERE w.template = ? ORDER BY w.version DESC LIMIT ?\
                  """)) {
            question.setString(1, template.name());
            question.setInt(2, SHOWN + 1);
            try (var answer = question.executeQuery()) {
              var versions = new ArrayList<EarlierWords>();
              while (answer.next()) {
                versions.add(
                    new EarlierWords(
                        answer.getInt(1),
                        answer.getObject(2, OffsetDateTime.class).toInstant(),
                        answer.getString(3),
                        Wordings.textOf(answer.getString(4), answer.getString(5))));
              }
              return new Earlier(versions.stream().limit(SHOWN).toList(), versions.size() > SHOWN);
            }
          }
        });
  }
}
