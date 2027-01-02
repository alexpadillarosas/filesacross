package com.filesacross.server.testing;

import io.restassured.filter.Filter;
import io.restassured.filter.FilterContext;
import io.restassured.response.Response;
import io.restassured.specification.FilterableRequestSpecification;
import io.restassured.specification.FilterableResponseSpecification;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import tools.jackson.databind.ObjectMapper;

/**
 * No answer has a null. What isn't there is left out, as the API documents say, and the pages ask
 * for "undefined". Every test that asks the server checks it, so a new endpoint is checked by
 * itself.
 */
public final class NoNulls implements Filter {

  private static final ObjectMapper JSON = new ObjectMapper();

  @Override
  public Response filter(
      FilterableRequestSpecification asked,
      FilterableResponseSpecification expected,
      FilterContext context) {
    var answer = context.next(asked, expected);
    var type = answer.contentType();
    if (type != null && type.contains("json")) {
      var found = nullsIn(answer.asString());
      if (!found.isEmpty()) {
        // Never what is in it, because that can be private.
        throw new AssertionError(
            "%s %s answers with null: %s"
                .formatted(asked.getMethod(), asked.getUserDefinedPath(), found));
      }
    }
    return answer;
  }

  /**
   * Everything that an answer can have. What is empty is left out of it, so only this shows a field
   * that somebody added.
   */
  public static List<String> fieldsOf(Class<? extends Record> answer) {
    return Stream.of(answer.getRecordComponents()).map(RecordComponent::getName).toList();
  }

  /** Where they are. */
  static List<String> nullsIn(String json) {
    var found = new ArrayList<String>();
    if (!json.isEmpty()) {
      look("", JSON.readValue(json, Object.class), found);
    }
    return found;
  }

  private static void look(String place, Object value, List<String> found) {
    switch (value) {
      case null -> found.add(place);
      case Map<?, ?> parts -> parts.forEach((name, part) -> look(place + "." + name, part, found));
      case List<?> parts -> parts.forEach(part -> look(place + "[]", part, found));
      default -> {}
    }
  }
}
