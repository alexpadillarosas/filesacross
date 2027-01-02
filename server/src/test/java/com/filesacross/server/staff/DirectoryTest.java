package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.NoNulls.fieldsOf;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.history.History;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.NewEntry;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Finding an Old Practice, and adding one that is missing (Story 2.1). */
@ServerTest
class DirectoryTest {

  private static final String STAFF = "STAFF";
  private static final String LOCK =
      "SELECT pg_advisory_xact_lock(hashtext('filesacross new directory entry'))";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject DataSource dataSource;
  @Inject History history;

  private Both both;
  private Person staff;
  private String session;
  private Person otherStaff;
  private String otherSession;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    staff = practices.person(both.one(), STAFF);
    session = practices.sessionOf(staff);
    otherStaff = practices.person(both.other(), STAFF);
    otherSession = practices.sessionOf(otherStaff);
    helper.asAdministrator("TRUNCATE core.history, transfers.directory_entry CASCADE");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static String path(Practice practice, String what) {
    return "/api/staff/practices/%s/directory/%s".formatted(practice.id(), what);
  }

  private Response search(String text) {
    return postIn(session, path(both.one(), "search"), Map.of("text", text));
  }

  private List<String> found(String text) {
    var answer = search(remember(text));
    answer.then().statusCode(200);
    return answer.jsonPath().getList("entries.name", String.class);
  }

  private static Map<String, Object> details(
      String name, String suburb, String state, String phone) {
    var details = new HashMap<String, Object>();
    details.put("name", remember(name));
    details.put("suburb", suburb);
    details.put("state", state);
    details.put("phone", remember(phone));
    details.put("listing", "https://harbour.example/contact");
    return details;
  }

  private static Map<String, Object> harbour() {
    return details("Harbour Medical", "Nowra", "NSW", "(02) 5550 1234");
  }

  private static Map<String, Object> form(
      Person who, Map<String, Object> details, List<String> shown) {
    return new HashMap<>(
        Map.of(
            "form", UUID.randomUUID(), "typedBy", who.email(), "details", details, "shown", shown));
  }

  private Response add(Map<String, Object> form) {
    return postIn(session, path(both.one(), "entries"), form);
  }

  private Response addFromOther(Map<String, Object> form) {
    return postIn(otherSession, path(both.other(), "entries"), form);
  }

  private String added(Map<String, Object> details) {
    var answer = add(form(staff, details, List.of()));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("id");
  }

  private Response check(Map<String, Object> details) {
    return postIn(session, path(both.one(), "entries/check"), details);
  }

  private List<String> stored(String columns) {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', "
            + columns
            + ") FROM transfers.directory_entry ORDER BY name, phone");
  }

  private List<String> additions() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', practice_id, added_by, entry_id) FROM transfers.directory_addition
        ORDER BY 1\
        """);
  }

  private List<String> emails() {
    return helper.asAdministrator(
        """
        SELECT coalesce(unconfirmed_email, 'none') FROM transfers.directory_addition ORDER BY 1\
        """);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** FIND: by a part of each, and never with anything else than these fields. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "harbour",
        "arbou",
        "medical nowra",
        "Nowra",
        "owr",
        "5550",
        "(02) 5550 1234",
        "+61 2 5550 12",
        "02 5550",
        "ＨＡＲＢＯＵＲ",
        "har\u200bbour",
        "  Harbour\u00a0\u00a0Medical ",
        "Hárbour",
        "Hårbøur",
        "nowra nsw",
        // A usual word that the entry doesn't have hides nothing.
        "Harbour Medical Centre",
        "Harbour Clinic Nowra",
        "The Harbour and Family Practice",
        // Together with a phone number, or a part of it.
        "Harbour 5550 1234",
        "Nowra 5550",
        "(02) 5550 1234 Harbour",
        "harbour, +61 2 5550 1234",
        "nowra harbour 1234",
        "harbour harbour harbour nowra harbour harbour harbour harbour harbour"
      })
  void isFoundByAPart(String typed) {
    var id = added(harbour());
    added(details("Invented Hill Clinic", "Ballarat", "VIC", "03 7010 9876"));

    var answer = search(remember(typed));
    answer.then().statusCode(200).body("more", equalTo(false)).body("tooShort", equalTo(false));
    var entry =
        Map.of(
            "id", id,
            "name", "Harbour Medical",
            "suburb", "Nowra",
            "state", "NSW",
            "phone", "0255501234",
            "listing", "https://harbour.example/contact",
            "emailState", "NOT_CONFIRMED");
    assertThat(answer.jsonPath().getList("entries")).isEqualTo(List.of(entry));
    // Nor can it ever say who added it.
    assertThat(fieldsOf(DirectoryResource.OldPracticeAnswer.class))
        .containsExactlyInAnyOrder(
            "id",
            "name",
            "suburb",
            "state",
            "phone",
            "listing",
            "emailState",
            "email",
            "sameAs",
            "rejected");
  }

  /** Digits are a part of a name too, and "and" is written in two ways. */
  @Test
  void aNameWithDigitsOrSignsIsFound() {
    added(details("Medical Centre 2000", "Ballarat", "VIC", "03 7010 9876"));
    added(details("Smith & Jones", "Kiama", "NSW", "02 5550 3333"));
    added(details("1st Avenue Rooms", "Orange", "NSW", "02 5550 4444"));
    assertThat(found("Medical Centre 2000")).containsExactly("Medical Centre 2000");
    assertThat(found("ballarat 2000")).containsExactly("Medical Centre 2000");
    assertThat(found("Smith and Jones")).containsExactly("Smith & Jones");
    assertThat(found("1st avenue")).containsExactly("1st Avenue Rooms");
    assertThat(found("Smith 5550 4444")).isEmpty();
  }

  /** Nothing else was typed, so they decide here. The one that has more of them comes first. */
  @Test
  void usualWordsAloneFindWhatHasThem() {
    added(harbour());
    added(details("Invented Hill Clinic", "Ballarat", "VIC", "03 7010 9876"));
    assertThat(found("medical")).containsExactly("Harbour Medical");
    assertThat(found("clinic")).containsExactly("Invented Hill Clinic");
    added(details("Harbour Rooms", "Kiama", "NSW", "02 5550 2222"));
    assertThat(found("Harbour Rooms")).containsExactly("Harbour Rooms", "Harbour Medical");
  }

  /** MISSPELT */
  @ParameterizedTest
  @ValueSource(
      strings = {"Harbor Medcal", "harbuor", "Habour Medical Nowra", "Harbour Medicle", "norwa"})
  void isFoundInSpiteOfASmallMistake(String typed) {
    added(harbour());
    added(details("Invented Hill Clinic", "Ballarat", "VIC", "03 7010 9876"));
    assertThat(found(typed)).containsExactly("Harbour Medical");
  }

  @Test
  void theOneThatFitsBestComesFirst() {
    added(details("Harbourside Dental Rooms", "Kiama", "NSW", "02 5550 1111"));
    added(harbour());
    added(details("Old Harbour Medical Rooms", "Ulladulla", "NSW", "02 5550 2222"));
    assertThat(found("Harbor Medical")).first().isEqualTo("Harbour Medical");
    assertThat(found("5550 2222")).first().isEqualTo("Old Harbour Medical Rooms");
  }

  /** NO_MATCH */
  @Test
  void whatIsNotThereIsNotFound() {
    added(harbour());
    search("Quixotic Zebra")
        .then()
        .statusCode(200)
        .body("entries", empty())
        .body("more", equalTo(false))
        .body("tooShort", equalTo(false));
  }

  /** SEARCH_SIGNS: no error, and never a list of everything. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        " ",
        "%",
        "%%%",
        "___",
        "_",
        "'",
        "\"",
        "\\",
        "'; --",
        "a",
        "ab",
        "7",
        "\u200b\u200b\u200b",
        "\u0000",
        "％％％",
        "*.*",
        "<% %>",
        "🙂🙂🙂",
        // What every number can begin with.
        "+61",
        "+61 2",
        "+61 (0)2",
        "0061 2",
        "(02)"
      })
  void tooLittleFindsNothing(String typed) {
    added(harbour());
    // The others are so short that they stand in every log.
    if (typed.length() > 3 || typed.codePoints().anyMatch(sign -> sign > 0x2FFF)) {
      remember(typed);
    }
    search(typed)
        .then()
        .statusCode(200)
        .body("entries", empty())
        .body("more", equalTo(false))
        .body("tooShort", equalTo(true))
        .body("tooLong", equalTo(false));
  }

  /** One sign can stand for many words. */
  @ParameterizedTest
  @MethodSource
  void tooMuchFindsNothing(String typed) {
    added(harbour());
    search(remember(typed))
        .then()
        .statusCode(200)
        .body("entries", empty())
        .body("tooShort", equalTo(false))
        .body("tooLong", equalTo(true));
  }

  static List<String> tooMuchFindsNothing() {
    return List.of(
        "x".repeat(201), "harbour".repeat(1000), "\uFDFA".repeat(12), "\uFDFA".repeat(200));
  }

  @Test
  void strangeTextIsNoError() {
    added(harbour());
    for (var typed :
        List.of(
            "x".repeat(200),
            "harbour ".repeat(25).strip(),
            "a b c d e f g h i j k l",
            "medicalcentre".repeat(15),
            "+61 harbour",
            "harbour +",
            "harbour ()",
            "har%",
            "h_rbour",
            "診療所診療所",
            "\ud800abc")) {
      if (!typed.contains("\ud800")) {
        remember(typed);
      }
      search(typed)
          .then()
          .statusCode(200)
          .body("tooShort", equalTo(false))
          .body("tooLong", equalTo(false));
    }
    assertThat(found("har%")).containsExactly("Harbour Medical");
    assertThat(found("x".repeat(200))).isEmpty();
    postIn(session, path(both.one(), "search"), Map.of())
        .then()
        .statusCode(400)
        .body("code", equalTo("bad-request"));
  }

  /** ADD, also without an email. It is saved as it was shown, and found at once by everybody. */
  @Test
  void aMissingOneIsAddedAndCanBeUsedAtOnce() {
    var details = harbour();
    details.put("name", " Harbour\u200b  Medical ");
    details.put("email", remember("Rooms@Harbour.example"));
    check(details)
        .then()
        .statusCode(200)
        .body("name", equalTo("Harbour Medical"))
        .body("phone", equalTo("0255501234"))
        .body("email", equalTo("rooms@harbour.example"))
        .body("similar", empty())
        .body("more", equalTo(false));
    assertThat(stored("id")).isEmpty();

    var answer = add(form(staff, details, List.of()));
    answer
        .then()
        .statusCode(200)
        .body("name", equalTo("Harbour Medical"))
        .body("emailState", equalTo("NOT_CONFIRMED"));
    // Every practice sees the entry, so the address that somebody typed isn't in it.
    assertThat(answer.asString()).doesNotContain("rooms@");
    var id = answer.jsonPath().getString("id");
    assertThat(stored("id, name, suburb, state, phone, listing, needs_approval"))
        .containsExactly(
            id + " Harbour Medical Nowra NSW 0255501234 https://harbour.example/contact f");
    assertThat(emails()).containsExactly("rooms@harbour.example");
    assertThat(additions()).containsExactly("%s %s %s".formatted(both.one().id(), staff.id(), id));
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_id, subject_id, details, practice_id,"
                    + " happened_at = '%s') FROM core.history".formatted(SignInHelper.START)))
        .containsExactly(
            "SHARED_ENTRY_ADDED %s %s {} %s t".formatted(staff.id(), id, both.one().id()));

    var seenByOther = postIn(otherSession, path(both.other(), "search"), Map.of("text", "harbour"));
    assertThat(seenByOther.jsonPath().getList("entries.id", String.class)).containsExactly(id);
    added(details("Invented Hill Clinic", "Ballarat", "VIC", "03 7010 9876"));
    assertThat(emails()).containsExactly("none", "rooms@harbour.example");
  }

  @ParameterizedTest
  @CsvSource({
    "0412 345 678, 0412345678",
    "+61 412 345 678, 0412345678",
    "13 12 34, 131234",
    "1300 555 123, 1300555123",
    "1800 555 123, 1800555123"
  })
  void everyKindOfNumberIsSaved(String typed, String saved) {
    added(details("Harbour Medical", "Nowra", "NSW", typed));
    assertThat(stored("phone")).containsExactly(saved);
    assertThat(found(typed)).containsExactly("Harbour Medical");
  }

  /** ADD_WRONG: everything together, and nothing is saved. */
  @Test
  void everythingWrongIsNamedTogether() {
    var all =
        contains(
            "NAME_MISSING",
            "SUBURB_MISSING",
            "STATE_MISSING",
            "PHONE_WRONG",
            "LISTING_WRONG",
            "EMAIL_WRONG");
    var wrong =
        Map.<String, Object>of(
            "name",
            " - ",
            "suburb",
            "\u200b",
            "phone",
            "5550 1234",
            "listing",
            "harbour.example",
            "email",
            "rooms");
    check(wrong).then().statusCode(422).body("code", equalTo("entry-wrong")).body("wrong", all);
    add(form(staff, wrong, List.of()))
        .then()
        .statusCode(422)
        .body("code", equalTo("entry-wrong"))
        .body("wrong", all);
    check(Map.of()).then().statusCode(422);
    var tooLong = details("a".repeat(201), "b".repeat(201), "NSW", "0255501234");
    check(tooLong).then().body("wrong", contains("NAME_TOO_LONG", "SUBURB_TOO_LONG"));
    // Few signs, but each of them stands for four words.
    var grows = details("\uFDFA".repeat(12), "\uFDFA".repeat(12), "NSW", "5550");
    var growing = contains("NAME_TOO_LONG", "SUBURB_TOO_LONG", "PHONE_WRONG");
    check(grows).then().statusCode(422).body("wrong", growing);
    add(form(staff, grows, List.of())).then().statusCode(422).body("wrong", growing);
    assertThat(stored("id")).isEmpty();
    assertThat(additions()).isEmpty();
    assertThat(helper.history()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://harbour.example",
        "javascript:alert(1)",
        "https://a@b.example",
        "https://10.0.0.1/",
        "",
        " "
      })
  void onlyAPublicPageWithHttpsIsTaken(String listing) {
    var details = harbour();
    details.put("listing", listing);
    check(details).then().statusCode(422).body("wrong", contains("LISTING_WRONG"));
  }

  /** SIMILAR: the same phone number, or a name like it in the same suburb. */
  @ParameterizedTest
  @CsvSource({
    "Other Name Entirely, Ballarat, VIC, 02 5550 1234",
    "Harbour Medical, Nowra, NSW, 02 5550 7777",
    "Harbor Medcal, Nowra, NSW, 02 5550 7777",
    "The Harbour Family Practice, Nowra, NSW, 02 5550 7777",
    "HARBOUR MEDICAL CENTRE, NOWRA, NSW, 02 5550 7777",
    "Harbour Medical, Nowra, VIC, 03 5550 7777",
    "Harbour Medical, Nowra NSW 2541, NSW, 02 5550 7777",
    "Harbour Medical, NowraNSW, NSW, 02 5550 7777",
    "Harbour Medical, 'Nowra (Shoalhaven City, near the hospital)', NSW, 02 5550 7777",
    "Harbour Medical, Norwa, NSW, 02 5550 7777",
    "Harbour Medical, Nwora, NSW, 02 5550 7777",
    "Harb0ur Medical, Nowra, NSW, 02 5550 7777",
    "Harb-our Medical, Nowra, NSW, 02 5550 7777",
    "HarbourMedical, Nowra, NSW, 02 5550 7777",
    "Harbour Medcal Nowra, Nowra Harbour, NSW, 02 5550 7777"
  })
  void whatLooksLikeAnotherIsShownBeforeItIsSaved(
      String name, String suburb, String state, String phone) {
    var first = added(harbour());
    var details = details(name, suburb, state, phone);
    check(details).then().statusCode(200).body("similar.id", contains(first));
    var form = form(staff, details, List.of());
    add(form)
        .then()
        .statusCode(409)
        .body("code", equalTo("entry-similar"))
        .body("entries.id", contains(first));
    assertThat(stored("id")).containsExactly(first);
    assertThat(additions()).hasSize(1);

    // The person has seen it, and means another one. It is marked, and nobody is told.
    form.put("shown", List.of(first));
    var answer = add(form);
    answer.then().statusCode(200);
    assertThat(answer.asString()).doesNotContainIgnoringCase("approval");
    assertThat(stored("id, needs_approval"))
        .containsExactlyInAnyOrder(first + " f", answer.jsonPath().getString("id") + " t");
    assertThat(found(name)).contains(name);
  }

  /** The one with the same phone number comes first, and those that were shown are sent again. */
  @Test
  void oneThatWasNotShownYetIsShownWithTheOthers() {
    var sameName = added(harbour());
    var samePhone = added(details("Zebra Rooms", "Ballarat", "VIC", "02 5550 7777"));
    var details = details("Harbour Medical", "Nowra", "NSW", "02 5550 7777");
    for (var shown : List.of(List.of(sameName), List.of(samePhone))) {
      add(form(staff, details, shown))
          .then()
          .statusCode(409)
          .body("code", equalTo("entry-similar"))
          .body("entries.id", contains(samePhone, sameName))
          .body("more", equalTo(false));
    }
    assertThat(stored("id")).hasSize(2);
    add(form(staff, details, List.of(sameName, samePhone))).then().statusCode(200);
  }

  /** Only the first 10 are sent, and whoever saw those has seen what the page can show. */
  @Test
  void moreThanTheListHoldsIsSaid() {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
        SELECT gen_random_uuid(), 'Harbour Medical', 'Nowra', 'NSW', '03' || (60000000 + n),
          'https://listing.example/' || n, false
        FROM generate_series(1, 11) n\
        """);
    var checked = check(harbour());
    checked.then().statusCode(200).body("more", equalTo(true));
    var shown = checked.jsonPath().getList("similar.id", String.class);
    assertThat(shown).hasSize(10);
    var refused = add(form(staff, harbour(), shown.subList(1, 10)));
    refused.then().statusCode(409).body("more", equalTo(true));
    assertThat(refused.jsonPath().getList("entries.id", String.class)).isEqualTo(shown);
    add(form(staff, harbour(), shown)).then().statusCode(200);
  }

  @ParameterizedTest
  @CsvSource({
    "Harbour Medical, Kiama, NSW, 02 5550 7777",
    "Invented Hill Clinic, Ballarat, VIC, 03 5550 7777",
    "City Medical Centre, Nowra, NSW, 02 5550 7777",
    "Nowra Medical Clinic, Nowra, NSW, 02 5550 7777",
    "Nowra Family Practice, Nowra, NSW, 02 5550 7777",
    "Medical Centre, Nowra, NSW, 02 5550 7777",
    "Smith and Jones, Nowra, NSW, 02 5550 7777",
    "Barbara Medical, Nowra, NSW, 02 5550 7777"
  })
  void anotherOneIsNotTakenForTheSame(String name, String suburb, String state, String phone) {
    added(harbour());
    check(details(name, suburb, state, phone)).then().statusCode(200).body("similar", empty());
  }

  /** Practices of one suburb, whose names have something in common. */
  @ParameterizedTest
  @CsvSource({
    "Nowra Medical Centre, Nowra Family Practice",
    "Hill Clinic, Hall Clinic",
    "Smith and Jones, Smith and Miller",
    "Harbour View Medical, Harbour Bridge Medical",
    "1st Avenue Clinic, 2nd Avenue Clinic",
    "Medical Centre 2000, Medical Centre 3000"
  })
  void neighboursAreNotTakenForTheSame(String name, String other) {
    added(details(name, "Nowra", "NSW", "02 5550 1234"));
    check(details(other, "Nowra", "NSW", "02 5550 7777"))
        .then()
        .statusCode(200)
        .body("similar", empty());
  }

  /** Names of usual words only, with and without the suburb. */
  @ParameterizedTest
  @CsvSource({
    "Medical Centre, Medical Centre",
    "Nowra Medical Centre, Medical Centre",
    "Medical Centre, Nowra Medical Centre",
    "Nowra Medical Centre, Nowra Medical Clinic"
  })
  void usualWordsDecideWhenThereAreNoOthers(String name, String other) {
    var first = added(details(name, "Nowra", "NSW", "02 5550 1234"));
    check(details(other, "Nowra", "NSW", "02 5550 7777"))
        .then()
        .statusCode(200)
        .body("similar.id", contains(first));
  }

  /** It can be used at once all the same, and nobody is told. */
  @ParameterizedTest
  @CsvSource({
    // A Cyrillic letter that looks like a Latin one.
    "H\u0430rbour Medical, Nowra",
    "Harbour Medical, N\u043ewra",
    // Each in one alphabet, but not in the same.
    "\u0425\u0430\u0440\u0431\u043e\u0440, Nowra",
    // Unusual letters that look like others.
    "H\u0251rbour Medical, Nowra",
    "Harbour Medical, N\u1d0fwra",
    "Harbour Medical, \u8a3a\u7642\u6240",
    "Harb0ur Medical, Nowra",
    "Harbour Medical, N0wra",
    "0cean Medical, Nowra",
    "Alpha Bravo Delta Foxtrot Kilo Lima Oscar, Nowra"
  })
  void unusualLettersAndWordsAreMarked(String name, String suburb) {
    var answer = add(form(staff, details(name, suburb, "NSW", "02 5550 7777"), List.of()));
    answer.then().statusCode(200);
    assertThat(answer.asString()).doesNotContainIgnoringCase("approval");
    assertThat(stored("needs_approval")).containsExactly("t");
  }

  @ParameterizedTest
  @CsvSource({
    "Medical Centre 2000, Nowra",
    "1st Avenue Clinic, Nowra 2541",
    "24hr Medical, Nowra",
    "Médecins O'Brien, L'Île-Perrot",
    "Me\u0301decins O\u2019Brien, Nowra",
    "Łódź & Çelik (Family) Practice, Nowra",
    "The Harbour Street Family Medical Centre and Skin Clinic, Nowra"
  })
  void anOrdinaryNameIsNotMarked(String name, String suburb) {
    added(details(name, suburb, "NSW", "02 5550 7777"));
    assertThat(stored("needs_approval")).containsExactly("f");
  }

  /** SENT_TWICE, also after a lost answer, and also at the same moment. */
  @Test
  void theSameFormAddsOne() throws Exception {
    var form = form(staff, harbour(), List.of());
    var answers = helper.whileLocked(LOCK, () -> add(form), () -> add(form));
    var id = answers.getFirst().get().jsonPath().getString("id");
    for (var answer : answers) {
      answer.get().then().statusCode(200).body("id", equalTo(id));
    }
    add(form).then().statusCode(200).body("id", equalTo(id));
    assertThat(stored("id")).containsExactly(id);
    assertThat(helper.history()).hasSize(1);

    var changed = new HashMap<>(form);
    changed.put("details", details("Harbour Medical Two", "Nowra", "NSW", "0255501234"));
    add(changed)
        .then()
        .statusCode(409)
        .body("code", equalTo("form-used"))
        .body("entries.id", contains(id));
    assertThat(stored("id")).containsExactly(id);
  }

  /** The email counts too, although no answer about the entry says it. */
  @Test
  void theSameFormWithAnotherEmailIsNotTheSame() {
    var details = harbour();
    details.put("email", remember("rooms@harbour.example"));
    var form = form(staff, details, List.of());
    var id = add(form).jsonPath().getString("id");
    add(form).then().statusCode(200).body("id", equalTo(id));
    for (var email : new String[] {remember("desk@harbour.example"), null}) {
      var changed = new HashMap<>(details);
      changed.put("email", email);
      form.put("details", changed);
      var answer = add(form);
      answer
          .then()
          .statusCode(409)
          .body("code", equalTo("form-used"))
          .body("entries.id", contains(id));
      assertThat(answer.asString()).doesNotContain("rooms@");
    }
    assertThat(emails()).containsExactly("rooms@harbour.example");
  }

  /** Whoever adds an entry waits for its own person first, so that nobody waits for that. */
  @Test
  void aPracticeThatWaitsHoldsUpNoOther() throws Exception {
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.person WHERE id = '%s' FOR UPDATE".formatted(staff.id()),
            () -> add(form(staff, harbour(), List.of())),
            () -> addFromOther(form(otherStaff, numbered(1), List.of())).then().statusCode(200));
    answer.then().statusCode(200);
  }

  /** Nothing was saved, and the same form works later. */
  @Test
  void whoWaitsTooLongIsAskedToTryAgain() throws Exception {
    var form = form(staff, harbour(), List.of());
    whileHeld(LOCK, () -> assertRefused(add(form), 503, "temporarily-unavailable"));
    assertThat(stored("id")).isEmpty();
    assertThat(additions()).isEmpty();
    assertThat(helper.history()).isEmpty();
    add(form).then().statusCode(200);
    whileHeld(
        "LOCK TABLE transfers.directory_entry",
        () -> assertRefused(search("harbour"), 503, "temporarily-unavailable"));
  }

  private void whileHeld(String lock, Runnable work) throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(lock);
      work.run();
      connection.rollback();
    }
  }

  /** A form of one practice says nothing to another one that sends the same ID. */
  @Test
  void aFormBelongsToItsPractice() {
    var form = form(staff, harbour(), List.of());
    add(form).then().statusCode(200);
    var other =
        form(
            otherStaff,
            details("Invented Hill Clinic", "Ballarat", "VIC", "0370109876"),
            List.of());
    other.put("form", form.get("form"));
    addFromOther(other).then().statusCode(200).body("name", equalTo("Invented Hill Clinic"));
  }

  /** TWO_AT_ONCE: whoever comes second is shown the first one, and adds nothing unseen. */
  @Test
  void twoPracticesAtTheSameMomentDontBothMissTheOther() throws Exception {
    var answers =
        helper.whileLocked(
            LOCK,
            () -> add(form(staff, harbour(), List.of())),
            () -> addFromOther(form(otherStaff, harbour(), List.of())));
    var first = answers.getFirst().get();
    var second = answers.getLast().get();
    first.then().statusCode(200);
    second
        .then()
        .statusCode(409)
        .body("code", equalTo("entry-similar"))
        .body("entries.id", contains(first.jsonPath().getString("id")));
    assertThat(stored("id")).hasSize(1);
    assertThat(additions()).hasSize(1);
  }

  /** OTHER_PRACTICE: no answer differs by who added an entry. */
  @Test
  void nobodyElseLearnsWhoAddedIt() {
    var id = added(harbour());
    var own = search("harbour").asString();
    var theirs = postIn(otherSession, path(both.other(), "search"), Map.of("text", "harbour"));
    assertThat(theirs.asString()).isEqualTo(own);

    var similar = details("Harbor Medical", "Nowra", "NSW", "0255507777");
    var checkedByOther = postIn(otherSession, path(both.other(), "entries/check"), similar);
    assertThat(checkedByOther.asString()).isEqualTo(check(similar).asString());
    var refused = addFromOther(form(otherStaff, similar, List.of()));
    assertThat(refused.asString())
        .isEqualTo(add(form(staff, similar, List.of())).asString())
        .contains(id);
    for (var answer : List.of(own, checkedByOther.asString(), refused.asString())) {
      assertThat(answer)
          .doesNotContain(
              both.one().id().toString(), both.one().name(), staff.id().toString(), staff.email());
      assertThat(withoutIds(answer)).doesNotContain("2026-");
    }

    // The database itself shows who did it only to that practice.
    var sql = "SELECT count(*) FROM transfers.directory_addition";
    assertThat(countAs(PracticeScope.of(both.one().id()), sql)).isEqualTo(1);
    assertThat(countAs(PracticeScope.of(both.other().id()), sql)).isZero();
    assertThat(countAs(PracticeScope.NONE, sql)).isZero();
    var history = "SELECT count(*) FROM core.history WHERE type = 'SHARED_ENTRY_ADDED'";
    assertThat(countAs(PracticeScope.of(both.one().id()), history)).isEqualTo(1);
    assertThat(countAs(PracticeScope.of(both.other().id()), history)).isZero();
  }

  /** The tables that everybody sees have no column for it, and no ID there holds a time. */
  @Test
  void theSharedTableDoesNotSayWhoOrWhen() {
    var id = UUID.fromString(added(harbour()));
    assertThat(id.version()).isEqualTo(4);
    assertThat(
            helper.asAdministrator(
                """
                SELECT attname FROM pg_attribute WHERE attrelid = 'transfers.directory_entry'::regclass
                  AND attnum > 0 AND NOT attisdropped ORDER BY attnum\
                """))
        .containsExactly(
            "id",
            "name",
            "suburb",
            "state",
            "phone",
            "listing",
            "needs_approval",
            "name_words",
            "suburb_words",
            "search_words",
            "same_as",
            "is_rejected");
    assertThat(
            helper.asAdministrator(
                """
                SELECT attname FROM pg_attribute WHERE attrelid = 'transfers.directory_address'::regclass
                  AND attnum > 0 AND NOT attisdropped ORDER BY attnum\
                """))
        // Nor whose email came back. The mark is only made by chance. Of the confirmation,
        // everybody may
        // see the day (D-85), which has no time and names nobody.
        .containsExactly("entry_id", "address", "problem", "mark", "confirmed_on");
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.directory_address"
                    + " WHERE uuid_extract_version(mark) IS DISTINCT FROM 4"))
        .containsExactly("0");
  }

  private int countAs(PracticeScope scope, String sql) {
    return transactions.run(
        scope,
        connection -> {
          try (var statement = connection.createStatement();
              var answer = statement.executeQuery(sql)) {
            answer.next();
            return answer.getInt(1);
          }
        });
  }

  /**
   * So that one practice can't fill the list. A form that was saved before still gets its answer.
   */
  @Test
  void aPracticeAddsOnlySoManyInADay() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry.per-day', 5)");
    var first = form(staff, numbered(0), List.of());
    add(first).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    for (var number = 1; number < 5; number++) {
      add(form(staff, numbered(number), List.of())).then().statusCode(200);
    }
    var next = form(staff, numbered(5), List.of());
    add(next)
        .then()
        .statusCode(429)
        .body("code", equalTo("entry-limit"))
        .body("nextAt", equalTo("2026-12-25T01:00:00Z"));
    assertThat(stored("id")).hasSize(5);
    add(first).then().statusCode(200);
    addFromOther(form(otherStaff, numbered(6), List.of())).then().statusCode(200);

    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)));
    session = practices.sessionOf(staff);
    add(next).then().statusCode(200);
  }

  private static Map<String, Object> numbered(int number) {
    var names =
        List.of("Quartz", "Bluebell", "Sandstone", "Wombat", "Jacaranda", "Echidna", "Fern");
    return details(names.get(number) + " Rooms", "Nowra", "NSW", "025550400" + number);
  }

  /** An old page of somebody else in the same browser. */
  @Test
  void whatSomebodyElseTypedIsNotSaved() {
    var form = form(staff, harbour(), List.of());
    form.put("typedBy", practices.person(both.one(), "PRACTICE_ADMIN").email());
    assertRefused(add(form), 404, "not-found");
    form.put("typedBy", null);
    assertRefused(add(form), 400, "bad-request");
    assertThat(stored("id")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"form", "details", "shown"})
  void aRequestWithoutSomethingIsRefused(String part) {
    var form = form(staff, harbour(), List.of());
    form.put(part, null);
    assertRefused(add(form), 400, "bad-request");
    assertThat(stored("id")).isEmpty();
  }

  /** Staff may add too, so whoever loses the other role while waiting still adds it. */
  @Test
  void whoBecomesStaffWhileWaitingStillAddsIt() throws Exception {
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var asAdmin = practices.sessionOf(admin);
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(both.one().id()),
            () -> postIn(asAdmin, path(both.one(), "entries"), form(admin, harbour(), List.of())),
            () ->
                helper.asAdministrator(
                    "UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(admin.id())));
    answer.then().statusCode(200);
  }

  @Test
  void nothingIsAddedWhenRecordTransfersAreSwitchedOffMeanwhile() throws Exception {
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(both.one().id()),
            () -> add(form(staff, harbour(), List.of())),
            () -> practices.switchOff(both.one()));
    assertRefused(answer, 403, "product-off");
    assertThat(stored("id")).isEmpty();
  }

  /**
   * With 10,000 entries. A time would depend on the computer, so this looks at how PostgreSQL finds
   * them: only by the index.
   */
  @Test
  void aSearchIsFastWithManyEntries() {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
        SELECT gen_random_uuid(),
          (ARRAY['Acacia', 'Banksia', 'Coral', 'Dune', 'Emu', 'Fig', 'Grevillea', 'Heron', 'Iris',
            'Jarrah'])[1 + n % 10] || ' ' ||
          (ARRAY['Street', 'Park', 'Hill', 'Road', 'Valley', 'Plaza', 'Beach'])[1 + n % 7] || ' ' ||
          (ARRAY['Medical Centre', 'Clinic', 'Family Practice'])[1 + n % 3] || ' ' || n,
          (ARRAY['Kiama', 'Ballarat', 'Cairns', 'Broome', 'Hobart', 'Whyalla', 'Darwin',
            'Orange', 'Bendigo', 'Mackay', 'Geelong'])[1 + n % 11],
          (ARRAY['NSW', 'VIC', 'QLD', 'SA', 'WA', 'TAS'])[1 + n % 6],
          '03' || (60000000 + n * 7), 'https://listing.example/' || n, false
        FROM generate_series(1, 10000) n\
        """);
    helper.asAdministrator("ANALYZE transfers.directory_entry");
    added(harbour());
    assertThat(found("Harbor Medcal")).first().isEqualTo("Harbour Medical");
    assertThat(found("5550 1234")).containsExactly("Harbour Medical");
    // Many fit, and only some are sent.
    var many = search("medical centre");
    many.then().statusCode(200).body("more", equalTo(true));
    assertThat(many.jsonPath().getList("entries")).hasSize(10);

    // The real statements, as PostgreSQL counted what they read.
    var scope = PracticeScope.of(both.one().id());
    for (var typed :
        List.of(
            "Harbor Medcal",
            "medical centre",
            "555",
            "norwa",
            "nsw",
            "nowra 5550",
            "clinic 2000")) {
      assertReadsOnlyTheIndex(typed, directory -> directory.search(scope, typed));
    }
    for (var name :
        List.of("Harbor Medcal", "Medical Centre", "Park Street Road Hill Beach Coral")) {
      var typed =
          new NewEntry.Typed(
              name, "Kiama", AustralianState.NSW, "0255509999", "https://listing.example", null);
      assertReadsOnlyTheIndex(name, directory -> directory.check(scope, typed));
    }
  }

  private void assertReadsOnlyTheIndex(String what, Consumer<Directory> work) {
    var reads = new ArrayList<Reads>();
    work.accept(new Directory(new Transactions(countingReads(reads)), history, clock));
    assertThat(reads).as(what).hasSize(1);
    assertThat(reads.getFirst().table()).as("%s: whole table read", what).isZero();
    assertThat(reads.getFirst().index()).as("%s: index used", what).isPositive();
  }

  /** Notes, before each transaction ends, how it read the entries. */
  private DataSource countingReads(List<Reads> reads) {
    return standingFor(
        DataSource.class,
        (method, arguments) -> {
          var connection = (Connection) method.invoke(dataSource, arguments);
          // PostgreSQL can still hold counts of the transactions before.
          var before = readsSoFar(connection);
          return standingFor(
              Connection.class,
              (called, with) -> {
                if (called.getName().equals("commit")) {
                  var now = readsSoFar(connection);
                  reads.add(new Reads(now.table - before.table, now.index - before.index));
                }
                return called.invoke(connection, with);
              });
        });
  }

  /** How often the whole table was read, and how often the index. */
  private record Reads(long table, long index) {}

  private static Reads readsSoFar(Connection connection) throws SQLException {
    try (var statement = connection.createStatement();
        var answer =
            statement.executeQuery(
                """
                SELECT seq_scan, idx_scan FROM pg_stat_xact_user_tables
                WHERE relid = 'transfers.directory_entry'::regclass\
                """)) {
      return answer.next() ? new Reads(answer.getLong(1), answer.getLong(2)) : new Reads(0, 0);
    }
  }

  private interface Called {
    Object with(Method method, Object[] arguments)
        throws ReflectiveOperationException, SQLException;
  }

  private static <T> T standingFor(Class<T> type, Called called) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> called.with(method, arguments)));
  }
}
