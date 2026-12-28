package com.filesacross.server.access;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.signin.SecretToken;
import com.filesacross.transfers.requests.LinkAnswer.Issued;
import jakarta.ws.rs.core.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LinkCookiesTest {

  private static final Instant NOW = Instant.parse("2026-12-24T01:00:00Z");

  /** As a browser does it. */
  private static void keep(Map<String, Cookie> jar, Iterable<String> values) {
    for (var value : values) {
      var name = value.substring(0, value.indexOf('='));
      var content = value.substring(name.length() + 1, value.indexOf(';'));
      if (value.endsWith("Max-Age=0")) {
        jar.remove(name);
      } else {
        jar.put(name, new Cookie.Builder(name).value(content).build());
      }
    }
  }

  @Test
  void theNewestOfManyLinksWorkAndTheHeaderStaysSmall() {
    var jar = new HashMap<String, Cookie>();
    var links = new ArrayList<UUID>();
    var tokens = new HashMap<UUID, Issued>();
    for (var number = 0; number < 25; number++) {
      var link = UUID.randomUUID();
      var issued = new Issued(SecretToken.next(), SecretToken.next(), Duration.ofDays(30));
      links.add(link);
      tokens.put(link, issued);
      keep(jar, new LinkCookies(jar).keeping(link, issued, NOW.plusSeconds(number)));
    }
    var cookies = new LinkCookies(jar);
    for (var link : links.subList(5, 25)) {
      assertThat(cookies.visit(link)).isEqualTo(tokens.get(link).visit());
      assertThat(cookies.remembered(link)).isEqualTo(tokens.get(link).remembered());
    }
    for (var link : links.subList(0, 5)) {
      assertThat(cookies.visit(link)).isNull();
      assertThat(cookies.remembered(link)).isNull();
    }
    var header = 0;
    for (var cookie : jar.values()) {
      header += cookie.getName().length() + cookie.getValue().length() + 3;
    }
    assertThat(jar).hasSize(2 * LinkCookies.MOST);
    assertThat(header).isLessThan(5000);
  }

  /** The same link again takes no place of another one. */
  @Test
  void aNewTokenForTheSameLinkRemovesNothing() {
    var jar = new HashMap<String, Cookie>();
    UUID last = null;
    for (var number = 0; number < LinkCookies.MOST; number++) {
      last = UUID.randomUUID();
      keep(
          jar, new LinkCookies(jar).keeping(last, new Issued(SecretToken.next(), null, null), NOW));
    }
    var again = new LinkCookies(jar).keeping(last, new Issued(SecretToken.next(), null, null), NOW);
    assertThat(again)
        .singleElement()
        .asString()
        .startsWith("__Host-link-visit-" + last + "=")
        .endsWith("; Path=/; Secure; HttpOnly; SameSite=Strict");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "x", "1.short", "1.", ".", "99999999999999999999.a"})
  void whatIsNotOursIsNoToken(String value) {
    var link = UUID.randomUUID();
    var name = "__Host-link-visit-" + link;
    var cookies =
        new LinkCookies(
            Map.of(
                name,
                new Cookie.Builder(name).value(value).build(),
                "__Host-link-visit-nothing",
                new Cookie.Builder("__Host-link-visit-nothing").value("a").build()));
    assertThat(cookies.visit(link)).isNull();
    assertThat(cookies.visit(null)).isNull();
  }
}
