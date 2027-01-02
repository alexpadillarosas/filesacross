package com.filesacross.server.access;

import static com.filesacross.server.testing.Sites.hostOf;
import static com.filesacross.server.testing.Sites.on;
import static com.filesacross.server.testing.Sites.otherHost;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

import com.filesacross.core.gate.Action;
import com.filesacross.server.testing.OwnFolder;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.web.Problem;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-19, and the list that Q-1 and Q-2 use. */
@ServerTest
class EndpointTest {

  static Stream<Endpoints.Endpoint> endpoints() {
    return Endpoints.all().stream();
  }

  @Test
  void theHandWrittenListHoldsExactlyTheRealEndpoints() {
    assertThat(
            endpoints()
                .map(endpoint ->
                    new EndpointRegistry.Entry(
                        endpoint.method(),
                        endpoint.path(),
                        endpoint.access().map(Access::signIn).orElse(null),
                        endpoint.access().map(access -> List.of(access.roles())).orElse(null),
                        endpoint.access().map(access -> access.action().work()).orElse(null),
                        null)))
        .as(
            "The endpoints in the code. Add a new one to EndpointRegistry.ENTRIES, with its sign-in,"
                + " its kind of work and how it is tried from the wrong practice")
        .containsExactlyInAnyOrderElementsOf(
            EndpointRegistry.ENTRIES.stream()
                .map(EndpointRegistry.Entry::withoutSeparation)
                .toList());
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void declaresItsAccess(Endpoints.Endpoint endpoint) {
    assertThat(endpoint.access()).as("@Access on %s", endpoint).isPresent();
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void belongsToOneApi(Endpoints.Endpoint endpoint) {
    assertThat(endpoint.path()).matches("/api/(staff|visitor)/.+");
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void isNotFoundOnTheOtherAddress(Endpoints.Endpoint endpoint) {
    var own = hostOf(endpoint.path());
    if (endpoint.access().orElseThrow().signIn() == SignIn.PAGE_VISITOR) {
      // Whatever is the matter with a public page, this is its one answer.
      // What needs a body looks at it first. This one is right for none of them.
      var request = on(own).header("Origin", "http://" + own);
      if (!endpoint.path().endsWith("/continue")) {
        request.contentType("application/json").body("{}");
      }
      request
          .request(endpoint.method(), endpoint.anyPath())
          .then()
          .statusCode(404)
          .body("code", equalTo("page-not-available"));
    } else if (AccessTest.isOfTheSupportView(endpoint)) {
      // Without a session it is as if it weren't there. SupportViewTest shows with one that it is,
      // and that it is only here.
      on(own)
          .header("Origin", "http://" + own)
          .request(endpoint.method(), endpoint.anyPath())
          .then()
          .statusCode(404);
    } else {
      on(own).request(endpoint.method(), endpoint.anyPath()).then().statusCode(not(equalTo(404)));
    }

    for (var host : List.of(otherHost(endpoint.path()), "localhost", "elsewhere.example")) {
      on(host)
          .request(endpoint.method(), endpoint.anyPath())
          .then()
          .statusCode(404)
          .contentType(Problem.MEDIA_TYPE)
          .body("code", equalTo("not-found"));
    }
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void isDescribedWithItsAccessAndErrors(Endpoints.Endpoint endpoint) throws IOException {
    var name = endpoint.path().startsWith("/api/staff/") ? "staff" : "visitor";
    var operation =
        document(name)
            .at("/paths")
            .path(endpoint.path())
            .path(endpoint.method().toLowerCase(Locale.ROOT));

    assertThat(operation.path("operationId").asString()).isEqualTo(endpoint.operationId());
    assertThat(operation.path("x-sign-in").asString())
        .isEqualTo(endpoint.access().orElseThrow().signIn().name());
    assertThat(texts(operation.path("x-roles")))
        .containsExactly(endpoint.access().orElseThrow().roles());

    var errors = new ArrayList<String>();
    operation
        .path("responses")
        .properties()
        .forEach(response -> {
          if (response.getKey().matches("[45]..")) {
            errors.add(response.getKey());
            assertThat(response.getValue().path("content").has(Problem.MEDIA_TYPE)).isTrue();
          }
        });
    assertThat(errors).as("errors declared by %s", endpoint).isNotEmpty();
  }

  @Test
  void theDocumentsHoldNothingElse() throws IOException {
    var operationIds = new ArrayList<String>();
    for (var name : List.of("staff", "visitor")) {
      for (var path : document(name).path("paths").properties()) {
        assertThat(path.getKey()).startsWith("/api/" + name + "/");
        path.getValue()
            .properties()
            .forEach(
                operation -> operationIds.add(operation.getValue().path("operationId").asString()));
      }
    }

    assertThat(operationIds)
        .doesNotHaveDuplicates()
        .containsExactlyInAnyOrderElementsOf(
            endpoints().map(Endpoints.Endpoint::operationId).toList());
  }

  @Test
  void anEndpointWithoutAccessIsNoticed() {
    var found =
        Endpoints.in(
            new ClassFileImporter()
                .importPath(
                    "target/test-classes/com/filesacross/server/access/EndpointTest$Forgotten.class"));

    assertThat(found).hasSize(1);
    assertThat(found.getFirst().access()).isEmpty();
    assertThat(found.getFirst().path()).isEqualTo("/api/staff/forgotten/{id}");
  }

  /**
   * Two lists of the same name are numbered, so a new one could rename those that a page uses
   * already, also in the other document.
   */
  @Test
  void everyListOfValuesHasItsOwnName() throws IOException {
    for (var name : List.of("staff", "visitor")) {
      assertThat(document(name).at("/components/schemas").propertyNames())
          .isNotEmpty()
          .noneMatch(schema -> schema.matches(".*\\d"));
    }
  }

  /**
   * Staff hear that files came, and get neither a file nor an address of one, before it was checked
   * (AD-7). The files that anybody gets are the forms that were signed. A scan of one on paper
   * comes only once it passed every check, for Staff, and once it was confirmed, for the Old
   * Practice: PaperScanTest and PaperSentTest show that. Whoever adds one here says why nobody gets
   * an unchecked file with it.
   */
  @Test
  void noEndpointGivesStaffAnIncomingFile() throws IOException {
    var ofUploads =
        EnumSet.of(
            Action.SEE_UPLOADS,
            Action.UPLOAD_FILE,
            Action.REMOVE_UPLOAD,
            Action.LEAVE_OUT_UPLOAD,
            Action.TAKE_BACK_UPLOADS,
            Action.CONFIRM_FILE,
            Action.SEND_RECORDS);
    assertThat(
            endpoints()
                .filter(endpoint -> ofUploads.contains(endpoint.access().orElseThrow().action())))
        .hasSize(12)
        .allSatisfy(endpoint -> {
          assertThat(endpoint.path()).startsWith("/api/visitor/links/{link}/");
          assertThat(endpoint.access().orElseThrow().signIn()).isEqualTo(SignIn.LINK_VISITOR);
        });

    var otherThanText = new ArrayList<String>();
    for (var name : List.of("staff", "visitor")) {
      for (var path : document(name).path("paths").properties()) {
        for (var operation : path.getValue().properties()) {
          for (var answer : operation.getValue().path("responses").properties()) {
            for (var type : answer.getValue().path("content").propertyNames()) {
              if (!type.equals("application/json") && !type.equals(Problem.MEDIA_TYPE)) {
                otherThanText.add(path.getKey() + " " + type);
              }
            }
          }
        }
      }
    }
    assertThat(otherThanText)
        .containsExactlyInAnyOrder(
            "/api/staff/practices/{practice}/requests/{request}/paper-form/look"
                + " application/octet-stream",
            "/api/visitor/links/{link}/paper-form application/octet-stream",
            "/api/staff/practices/{practice}/signing-packs/{pack}/signed-form/open"
                + " application/octet-stream",
            "/api/visitor/links/{link}/signed-form application/pdf");

    assertThat(document("visitor").at("/components/schemas").propertyNames())
        .contains("PartAddress", "UploadedFile", "UploadedFiles");
    assertThat(document("staff").at("/components/schemas").propertyNames())
        .doesNotContain("UploadedFile", "UploadedFiles");
    // Nor under another name: these stand only in what the visitor gets. Staff upload one thing, a
    // scan of a form on paper, and only its own two schemas may say how.
    var ofPaper =
        Map.of(
            "UploadLimits", Set.of("partSize"),
            "PaperScanFile", Set.of("partSize", "begun"));
    for (var schema : document("staff").at("/components/schemas").properties()) {
      var hidden =
          new HashSet<>(Set.of("partSize", "begun", "etag", "storedName", "uploadId", "download"));
      hidden.removeAll(ofPaper.getOrDefault(schema.getKey(), Set.of()));
      assertThat(schema.getValue().path("properties").propertyNames())
          .as(schema.getKey())
          .doesNotContainAnyElementsOf(hidden);
    }
  }

  /**
   * How a file is uploaded stands only with the scan of a form on paper. Otherwise a later endpoint
   * could give Staff the address of a file that an Old Practice sent.
   */
  @Test
  void onlyAPaperFormTellsStaffHowToUpload() throws IOException {
    var document = document("staff");
    var found = new ArrayList<String>();
    for (var path : document.path("paths").properties()) {
      for (var operation : path.getValue().properties()) {
        for (var schema : schemasOf(document, operation.getValue())) {
          if (Set.of("PartAddress", "ContinuedFile", "PaperScanFile", "UploadLimits")
              .contains(schema)) {
            found.add(operation.getKey() + " " + path.getKey() + " " + schema);
          }
        }
      }
    }
    var paper = "/api/staff/practices/{practice}/requests/{request}/paper-form";
    assertThat(found)
        .containsExactlyInAnyOrder(
            "get " + paper + " PaperScanFile",
            "get " + paper + " UploadLimits",
            "post " + paper + "/files/{file}/part PartAddress",
            "post " + paper + "/files/{file}/continue ContinuedFile");
  }

  /** The names of all schemas to which this leads, also through other schemas. */
  private static Set<String> schemasOf(JsonNode document, JsonNode from) {
    var names = new HashSet<String>();
    var next = new ArrayList<>(List.of(from));
    while (!next.isEmpty()) {
      for (var target : next.removeLast().findValuesAsString("$ref")) {
        var name = target.substring(target.lastIndexOf('/') + 1);
        if (names.add(name)) {
          next.add(document.at("/components/schemas").path(name));
        }
      }
    }
    return names;
  }

  /** The build writes the documents before the tests run. */
  private static JsonNode document(String name) throws IOException {
    return new ObjectMapper().readTree(Files.readString(OwnFolder.openApi(name)));
  }

  private static List<String> texts(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asString).toList();
  }

  /** Not a real endpoint: abstract, so the server ignores it. */
  @Path("api/staff/forgotten/")
  abstract static class Forgotten {
    @GET
    @Path("{id}")
    abstract String forgotten();
  }
}
