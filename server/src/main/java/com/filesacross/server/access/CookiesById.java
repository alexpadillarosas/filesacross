package com.filesacross.server.access;

import jakarta.ws.rs.core.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Cookies of one kind, one for each thing that a browser has open. Each has the ID of its thing in
 * its name, so windows with different ones never touch each other's, however late an answer comes
 * (Q-50). Because of {@code __Host-}, every call brings all of them, so there are never more than
 * some.
 *
 * <p>Before the token stands when it was given. That decides only which one goes first.
 */
final class CookiesById {

  /** More than anybody works on at once, and still a small header. */
  static final int MOST = 20;

  private static final Pattern VALUE = Pattern.compile("([0-9]{1,12})\\.([A-Za-z0-9_-]{43})");

  private record Kept(long since, String token) {}

  private final String prefix;
  private final Map<UUID, Kept> kept = new HashMap<>();

  CookiesById(String prefix, Map<String, Cookie> cookies) {
    this.prefix = prefix;
    cookies.forEach((name, cookie) -> {
      if (name.startsWith(prefix)) {
        try {
          var id = UUID.fromString(name.substring(prefix.length()));
          // Another spelling of the same ID isn't ours, and couldn't be removed.
          if (name.equals(prefix + id)) {
            kept.put(id, read(cookie.getValue()));
          }
        } catch (IllegalArgumentException _) {
          // Not ours.
        }
      }
    });
  }

  /** What isn't one of ours opens nothing, and is the first to go. */
  private static Kept read(String value) {
    var parts = VALUE.matcher(value == null ? "" : value);
    return parts.matches()
        ? new Kept(Long.parseLong(parts.group(1)), parts.group(2))
        : new Kept(0, null);
  }

  boolean isEmpty() {
    return kept.isEmpty();
  }

  /** The token, or null. Also null for no ID. */
  String token(UUID id) {
    var one = id == null ? null : kept.get(id);
    return one == null ? null : one.token();
  }

  /**
   * The values of {@code Set-Cookie} with which the browser keeps one more.
   *
   * @param time or null, so that the browser forgets it when it closes
   */
  List<String> keeping(UUID id, String token, Duration time, Instant now) {
    var others = new HashMap<>(kept);
    others.remove(id);
    var all = new ArrayList<String>();
    others.entrySet().stream()
        .sorted(Comparator.comparingLong(one -> one.getValue().since()))
        .limit(Math.max(0, others.size() - (MOST - 1)))
        .forEach(one -> all.add(TokenCookie.holding(prefix + one.getKey(), "", Duration.ZERO)));
    var value = now.getEpochSecond() + "." + token;
    all.add(
        time == null
            ? TokenCookie.holding(prefix + id, value)
            : TokenCookie.holding(prefix + id, value, time));
    return all;
  }
}
