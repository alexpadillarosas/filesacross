package com.filesacross.server.access;

import static com.filesacross.server.testing.Sites.hostOf;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.server.access.EndpointRegistry.Names;
import com.filesacross.server.testing.OwnFolder;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.transfers.requests.References;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Q-1 and Q-5: people of one practice try every endpoint with what belongs to the other. The answer
 * is the one for something that doesn't exist, and the other practice stays as it was.
 */
@ServerTest
class SeparationTest {

  /** The types of a value without parts. */
  private static final Set<String> SIMPLE = Set.of("string", "integer", "number", "boolean");

  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject TestClock clock;

  private Both both;

  static Stream<Endpoints.Endpoint> endpoints() {
    return Endpoints.all().stream();
  }

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    // So that the own practice may show itself to visitors, and send.
    practices.checkCompletely(both.one(), "0255501199");
    signOnThePage(both.one());
    signOnThePage(both.other());
  }

  /** A form from the public page, with an Old Practice that its Patient only wrote. */
  private void signOnThePage(TwoPractices.Practice practice) {
    helper.asAdministrator(
        """
        WITH pack AS (
          INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
            someone_else_signs, form_id, prepared_at, signed_at, practice_id)
          VALUES (gen_random_uuid(), 'Omar Tamsinworth', '1961-04-23', 'omar@patient.example',
            false, gen_random_uuid(), '%2$s', '%2$s', '%1$s')
          RETURNING id, practice_id),
        typed AS (
          INSERT INTO transfers.typed_recipient (pack_id, id, name, suburb, practice_id)
          SELECT id, gen_random_uuid(), '%3$s', 'Parkes', practice_id FROM pack
          RETURNING pack_id, id, practice_id)
        INSERT INTO transfers.request (id, pack_id, typed_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), pack_id, id, '%4$s', 'NEW_FROM_WEBSITE', '%2$s', '%2$s',
          practice_id FROM typed\
        """
            .formatted(practice.id(), clock.instant(), typedBy(practice), new References().next()));
  }

  private static String typedBy(TwoPractices.Practice practice) {
    return "Typed Rooms " + practice.signingPack().toString().substring(24);
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void whatBelongsToAnotherPracticeDoesNotExist(Endpoints.Endpoint endpoint) {
    var entry = EndpointRegistry.of(endpoint);
    if (entry.signIn() == SignIn.PAGE_VISITOR) {
      // So that only the visit of somebody else stands in the way.
      practices.checkCompletely(both.other(), "0255501188");
      practices.openPage(both.other());
    }
    var before = everythingOf(both.other());
    var reached = new ArrayList<Integer>();
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      for (var step : new String[] {null, "NEW_APP", "SAVE_CODES"}) {
        if (entry.separation() instanceof Names names) {
          var theirs = call(endpoint, names, both.other(), role, step);
          var missing = call(endpoint, names, nowhere(), role, step);

          assertThat(theirs.statusCode()).as("%s, %s", role, step).isEqualTo(missing.statusCode());
          assertThat(theirs.asString()).isEqualTo(missing.asString());
          assertThat(theirs.contentType()).isEqualTo(missing.contentType());
          assertNothingOfTheOther(theirs);
          reached.add(theirs.statusCode());
        } else {
          assertNothingOfTheOther(call(endpoint, new Names(List.of(), 0), null, role, step));
        }
      }
    }
    if (entry.separation() instanceof Names names) {
      assertThat(reached).as("The answers of %s", endpoint).contains(names.answer());
    }
    assertThat(everythingOf(both.other())).isEqualTo(before);
  }

  /** TWO_TABS: with the entry of one practice, the other doesn't exist, whatever the path says. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void whoeverHelpsOnePracticeReachesNothingOfAnother(Endpoints.Endpoint endpoint) {
    if (!EndpointRegistry.isReachedWhileHelping(endpoint)
        || !(EndpointRegistry.of(endpoint).separation() instanceof Names names)) {
      return;
    }
    var session = helper.signedIn(helper.account());
    var help = SignInHelper.startHelping(session, both.one().id());
    var before = everythingOf(both.other());
    for (var practice : List.of(both.other().id(), both.one().id())) {
      var theirs = callHelping(endpoint, names, practice, both.other(), session, help);
      var missing = callHelping(endpoint, names, practice, nowhere(), session, help);
      if (practice.equals(both.other().id())) {
        theirs.then().statusCode(404);
      }
      assertThat(theirs.statusCode()).isEqualTo(missing.statusCode());
      if (names.ids().size() > 1) {
        assertThat(theirs.asString()).isEqualTo(missing.asString());
      }
      assertNothingOfTheOther(theirs);
    }
    assertThat(everythingOf(both.other())).isEqualTo(before);
    assertThat(
            helper.asAdministrator(
                "SELECT subject_id FROM core.history WHERE type = 'PRACTICE_PAGE_SEEN'"))
        .doesNotContain(both.other().id().toString());
  }

  private static Response callHelping(
      Endpoints.Endpoint endpoint,
      Names names,
      UUID practice,
      TwoPractices.Practice from,
      String session,
      String help) {
    var path = endpoint.path().replace("{practice}", practice.toString());
    var body = new HashMap<String, Object>();
    for (var id : names.ids()) {
      var value = id.valueIn().apply(from);
      if (path.contains("{" + id.field() + "}")) {
        path = path.replace("{" + id.field() + "}", value.toString());
      } else if (!id.field().equals("practice")) {
        body.put(id.field(), value);
      }
    }
    return SignInHelper.callHelping(
        session, help, endpoint.method(), path, endpoint.method().equals("GET") ? null : body);
  }

  private void assertNothingOfTheOther(Response answer) {
    var other = both.other();
    assertThat(answer.asString())
        .doesNotContain(
            other.name(),
            other.id().toString(),
            other.formId().toString(),
            other.invitation().toString(),
            other.inviteForm().toString(),
            other.recoveryCodes().toString(),
            other.replyInbox().toString(),
            other.practiceAdmin().toString(),
            other.entryForm().toString(),
            other.directoryCall().toString(),
            other.callForm().toString(),
            other.signingPack().toString(),
            other.packForm().toString(),
            other.openForm().toString(),
            other.request().toString(),
            other.opening().toString(),
            other.openingPage().toString(),
            other.historyEntry().toString(),
            other.addressChange().toString(),
            other.link().toString(),
            other.stop().toString(),
            other.answer().toString(),
            other.press().toString(),
            other.note().toString(),
            other.notePress().toString(),
            other.delivery().toString(),
            other.upload().toString(),
            other.publicPage().toString(),
            TwoPractices.pageAddressOf(other),
            typedBy(other));
  }

  private static TwoPractices.Practice nowhere() {
    return new TwoPractices.Practice(
        UUID.randomUUID(),
        "Invented",
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID());
  }

  /** The fields come from the API document, so an ID can't be forgotten. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void theListSaysWhichIdsTheEndpointTakes(Endpoints.Endpoint endpoint) throws IOException {
    var found = idsIn(endpoint);
    var declared =
        EndpointRegistry.of(endpoint).separation() instanceof Names names
            ? names.ids().stream().map(EndpointRegistry.Id::field).toList()
            : List.<String>of();

    assertThat(declared)
        .as(
            "%s takes %s. Say so in EndpointRegistry with Names, so that they are tried from the"
                + " wrong practice. A field that names nothing stored belongs in NO_IDS",
            endpoint, found)
        .containsExactlyInAnyOrderElementsOf(found);
  }

  /** Whatever its type is, a field counts as an ID unless it is known to be none. */
  @Test
  void anIdIsFoundInThePathTheQueryAndTheBody() {
    var body =
        """
        {"properties": {"name": {"type": "string"}, "code": {"format": "uuid"},
          "many": {"items": {"$ref": "#/components/schemas/Inner"}},
          "ids": {"type": "array", "items": {"type": "string"}},
          "other": {"type": "integer"}, "one": {"$ref": "#/components/schemas/Id"}}}\
        """;

    assertThat(idsInBody(body))
        .containsExactlyInAnyOrder("id", "after", "code", "file", "ids", "one", "other");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"type\": \"object\"}",
        "{\"type\": \"object\", \"properties\": {}}",
        "{\"type\": \"object\", \"additionalProperties\": {\"type\": \"string\"}}",
        "{\"properties\": {\"name\": {\"type\": \"object\"}}}",
        "{\"properties\": {\"name\": {\"type\": \"array\"}}}"
      })
  void aBodyThatTheDocumentDoesNotDescribeIsRefused(String body) {
    assertThatThrownBy(() -> idsInBody(body))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("doesn't describe");
  }

  private static List<String> idsInBody(String schema) {
    var document =
        new ObjectMapper()
            .readTree(
                """
                {"components": {"schemas": {
                  "Inner": {"properties": {"file": {"format": "uuid"}}}, "Id": {"format": "uuid"}}}}\
                """);
    var operation =
        new ObjectMapper()
            .readTree(
                """
                {"parameters": [{"name": "id", "in": "path"}, {"name": "after", "in": "query"}],
                  "requestBody": {"content": {"application/json": {"schema": %s}}}}\
                """
                    .formatted(schema));
    return idsIn(document, operation);
  }

  private static List<String> idsIn(Endpoints.Endpoint endpoint) throws IOException {
    var name = endpoint.path().startsWith("/api/staff/") ? "staff" : "visitor";
    var document = new ObjectMapper().readTree(Files.readString(OwnFolder.openApi(name)));
    var ofPath = document.path("paths").path(endpoint.path());
    var ids = new ArrayList<>(idsIn(document, ofPath));
    ids.addAll(idsIn(document, ofPath.path(endpoint.method().toLowerCase(Locale.ROOT))));
    return ids;
  }

  private static List<String> idsIn(JsonNode document, JsonNode operation) {
    var ids = new ArrayList<String>();
    for (var parameter : operation.path("parameters")) {
      ids.add(parameter.path("name").asString());
    }
    for (var content : operation.path("requestBody").path("content")) {
      collect(document, "body", content.path("schema"), ids, 0);
    }
    return ids;
  }

  private static void collect(
      JsonNode document, String name, JsonNode schema, List<String> ids, int depth) {
    assertThat(depth).as("The body can't be read").isLessThan(20);
    var inner = new ArrayList<JsonNode>();
    if (schema.has("$ref")) {
      inner.add(document.at(schema.path("$ref").asString().substring(1)));
    }
    if (schema.path("items").isObject()) {
      inner.add(schema.path("items"));
    }
    for (var several : List.of("allOf", "anyOf", "oneOf")) {
      schema.path(several).forEach(inner::add);
    }
    inner.forEach(one -> collect(document, name, one, ids, depth + 1));
    var fields = schema.path("properties").properties();
    for (var field : fields) {
      collect(document, field.getKey(), field.getValue(), ids, depth + 1);
    }
    if (inner.isEmpty() && fields.isEmpty()) {
      var isUuid = schema.path("format").asString("").equals("uuid");
      assertThat(isUuid || SIMPLE.contains(schema.path("type").asString("")))
          .as("The API document doesn't describe what is in \"%s\"", name)
          .isTrue();
      if (isUuid || !EndpointRegistry.NO_IDS.contains(name)) {
        ids.add(name);
      }
    }
  }

  private Response call(
      Endpoints.Endpoint endpoint,
      Names names,
      TwoPractices.Practice from,
      String role,
      String step) {
    var isOfVisitor = endpoint.path().startsWith("/api/visitor/");
    var page = isOfVisitor ? practices.openPage(both.one()) : "";
    var cookie =
        isOfVisitor
            ? "%s=%s; %s; %s; %s"
                .formatted(
                    SignInHelper.VISITOR,
                    practices.openForm(both.one()),
                    practices.openLink(both.one()),
                    page,
                    // The same secret for the page that is asked for.
                    from == null
                        ? page
                        : page.replace(
                            both.one().publicPage().toString(), from.publicPage().toString()))
            : SignInHelper.COOKIE + "=" + practices.sessionOf(both.one(), role, step);
    var host = hostOf(endpoint.path());
    var request =
        on(host)
            .header("Origin", "http://" + host)
            .header("X-Forwarded-For", helper.otherAddress())
            .header("Cookie", cookie)
            .contentType("application/json");
    var path = endpoint.path();
    var body = new HashMap<String, Object>();
    for (var id : names.ids()) {
      var value = id.valueIn().apply(from);
      if (path.contains("{" + id.field() + "}")) {
        path = path.replace("{" + id.field() + "}", value.toString());
      } else {
        body.put(id.field(), value);
      }
    }
    if (!endpoint.method().equals("GET")) {
      request.body(body);
    }
    return request.request(endpoint.method(), path);
  }

  /** Every row of a practice, in every table, as text. */
  private List<String> everythingOf(TwoPractices.Practice practice) {
    var rows = new ArrayList<String>();
    for (var table :
        helper.asAdministrator(
            """
            SELECT attrelid::regclass FROM pg_attribute JOIN pg_class ON pg_class.oid = attrelid
            WHERE attname = 'practice_id' AND relkind = 'r' ORDER BY 1\
            """)) {
      rows.addAll(
          helper.asAdministrator(
              "SELECT '%s ' || t::text FROM %s t WHERE practice_id = '%s' ORDER BY 1"
                  .formatted(table, table, practice.id())));
    }
    rows.addAll(
        helper.asAdministrator(
            "SELECT p::text FROM core.practice p WHERE id = '%s'".formatted(practice.id())));
    assertThat(rows).hasSizeGreaterThan(8);
    return rows;
  }
}
