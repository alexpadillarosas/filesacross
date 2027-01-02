package com.filesacross.server.testing;

import static io.restassured.RestAssured.given;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NoNullsTest {

  @Test
  void findsEachNullAndNothingElse() {
    assertThat(NoNulls.nullsIn("{\"a\": null, \"b\": [{\"c\": 1}, {\"c\": null}, null]}"))
        .containsExactly(".a", ".b[].c", ".b[]");
    assertThat(NoNulls.nullsIn("null")).containsExactly("");
    assertThat(NoNulls.nullsIn("{\"a\": \"null\", \"b\": [], \"c\": {}, \"d\": 0, \"e\": false}"))
        .isEmpty();
    assertThat(NoNulls.nullsIn("")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"application/json", "application/problem+json;charset=UTF-8"})
  void failsWithThePlaceAndNeverWithWhatIsThere(String type) throws IOException {
    var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        call -> {
          var isBad = call.getRequestURI().getPath().equals("/bad");
          var body =
              "{\"who\": \"Zoe\"%s}".formatted(isBad ? ", \"by\": null" : "").getBytes(UTF_8);
          call.getResponseHeaders().add("Content-Type", type);
          call.sendResponseHeaders(200, body.length);
          call.getResponseBody().write(body);
          call.close();
        });
    server.start();
    try {
      var asked =
          given()
              .filter(new NoNulls())
              .baseUri("http://" + server.getAddress().getAddress().getHostAddress())
              .port(server.getAddress().getPort());
      assertThat(asked.get("/good").jsonPath().getString("who")).isEqualTo("Zoe");
      assertThatThrownBy(() -> asked.get("/bad"))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("[.by]")
          .hasMessageNotContaining("Zoe");
    } finally {
      server.stop(0);
    }
  }
}
