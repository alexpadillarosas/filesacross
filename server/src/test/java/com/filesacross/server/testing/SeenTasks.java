package com.filesacross.server.testing;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** What one person sees of the things that wait, in every place that says something about them. */
@ApplicationScoped
public class SeenTasks {

  private final SignInHelper helper;
  private final TwoPractices practices;

  SeenTasks(SignInHelper helper, TwoPractices practices) {
    this.helper = helper;
    this.practices = practices;
  }

  public Response ask(Practice practice, Person who, String what) {
    return getIn(
        practices.sessionOf(who), "/api/staff/practices/%s/%s".formatted(practice.id(), what));
  }

  public JsonPath of(Practice practice, Person who) {
    var answer = ask(practice, who, "needs-you");
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(200);
    return answer.jsonPath();
  }

  public JsonPath of(Practice practice) {
    return of(practice, practices.person(practice, "STAFF"));
  }

  public String mark(Practice practice, Person who) {
    var answer = ask(practice, who, "needs-you/mark");
    answer.then().statusCode(200);
    return answer.jsonPath().getString("mark");
  }

  public List<String> ids(Practice practice, Person who) {
    return of(practice, who).getList("tasks.id");
  }

  public List<String> ids(Practice practice) {
    return of(practice).getList("tasks.id");
  }

  /** The reasons of this row in their order, or nothing when there is no such row. */
  public List<String> reasons(Practice practice, String task) {
    List<String> found =
        of(practice).getList("tasks.find { it.id == '%s' }?.reasons?.reason".formatted(task));
    return found == null ? List.of() : found;
  }

  /**
   * "Needs you", the list, the Map, the search, the page of each Request and both marks say the
   * same to this person.
   */
  public void areTheSameEverywhere(Practice practice, Person who) {
    var session = practices.sessionOf(who);
    var here = "/api/staff/practices/%s/requests/".formatted(practice.id());
    var tasks = of(practice, who);
    List<String> ids = tasks.getList("tasks.id");
    assertThat(ids).doesNotHaveDuplicates();
    assertThat(mark(practice, who)).isEqualTo(tasks.getString("now.mark")).isNotNull();

    List<Map<String, Object>> rows = tasks.getList("tasks");
    var packs =
        rows.stream()
            // A form is one row for all of its Requests.
            .filter(row -> List.of("CORRECT_FORM", "SEND_FORM_AGAIN").contains(row.get("step")))
            .map(row -> (String) row.get("pack"))
            .toList();
    var expected = new TreeMap<String, Boolean>();
    for (var line :
        helper.asAdministrator(
            """
            SELECT id || ' ' || pack_id FROM transfers.request WHERE practice_id = '%s'
              AND status NOT IN ('COMPLETE', 'CLOSED')\
            """
                .formatted(practice.id()))) {
      var request = line.split(" ");
      expected.put(
          request[0],
          packs.contains(request[1])
              || rows.stream().anyMatch(row -> request[0].equals(row.get("request"))));
    }

    var listed = new ArrayList<Map<String, Object>>();
    Map<String, Object> after = null;
    do {
      var question = new HashMap<String, Object>(Map.of("list", "OPEN"));
      if (after != null) {
        question.put("after", after);
      }
      var part = json(postIn(session, here + "list", question));
      listed.addAll(part.getList("requests"));
      after = part.getMap("next");
    } while (after != null);
    assertThat(needing(listed)).as("the list").isEqualTo(expected);

    assertThat(needing(json(getIn(session, here + "open")).getList("requests")))
        .as("the Map")
        .isEqualTo(expected);

    var found = new ArrayList<Map<String, Object>>();
    for (var reference :
        helper.asAdministrator(
            """
            SELECT reference FROM transfers.request WHERE practice_id = '%s'
              AND status NOT IN ('COMPLETE', 'CLOSED')\
            """
                .formatted(practice.id()))) {
      found.addAll(
          json(postIn(session, here + "search", Map.of("text", reference, "statuses", List.of())))
              .getList("found.findAll { !it.similar }.request"));
    }
    assertThat(needing(found)).as("the search").isEqualTo(expected);

    for (var one : expected.entrySet()) {
      var page =
          json(
              postIn(
                  session,
                  here + one.getKey() + "/open",
                  Map.of("page", UUID.randomUUID(), "openedBy", who.email())));
      assertThat(page.getBoolean("waiting.needsAction")).as("its page").isEqualTo(one.getValue());
    }
  }

  private static JsonPath json(Response answer) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(200);
    return answer.jsonPath();
  }

  private static Map<String, Boolean> needing(List<Map<String, Object>> rows) {
    return rows.stream()
        .collect(
            Collectors.toMap(
                row -> (String) row.get("id"),
                row -> (Boolean) row.get("needsAction"),
                (one, other) -> one,
                TreeMap::new));
  }
}
