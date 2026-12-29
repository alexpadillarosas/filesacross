package com.filesacross.server.access;

import com.filesacross.transfers.requests.LinkAnswer;
import com.filesacross.transfers.requests.RequestLinks;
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
 * What a browser holds for Upload Links: one cookie for each link that it has open, and one for
 * each that needs no code there. Each has the ID of its link in its name, so windows with different
 * links never touch each other's, however late an answer comes (Q-50). Because of {@code __Host-},
 * every call brings all of them, so there are never more than some of each kind.
 *
 * <p>Before the token stands when it was given. That decides only which one goes first.
 */
public final class LinkCookies implements RequestLinks.Browser {

  /** Of each kind. More links than anybody works on at once, and still a small header. */
  static final int MOST = 20;

  private static final Pattern VALUE = Pattern.compile("([0-9]{1,12})\\.([A-Za-z0-9_-]{43})");

  private enum Kind {
    VISIT("__Host-link-visit-"),
    REMEMBERED("__Host-link-remembered-");

    private final String prefix;

    Kind(String prefix) {
      this.prefix = prefix;
    }
  }

  private record Kept(long since, String token) {}

  private final Map<Kind, Map<UUID, Kept>> kept = new HashMap<>();

  public LinkCookies(Map<String, Cookie> cookies) {
    for (var kind : Kind.values()) {
      var ofKind = new HashMap<UUID, Kept>();
      cookies.forEach((name, cookie) -> {
        if (name.startsWith(kind.prefix)) {
          try {
            var link = UUID.fromString(name.substring(kind.prefix.length()));
            // Another spelling of the same ID isn't ours, and couldn't be removed.
            if (name.equals(kind.prefix + link)) {
              ofKind.put(link, read(cookie.getValue()));
            }
          } catch (IllegalArgumentException _) {
            // Not ours.
          }
        }
      });
      kept.put(kind, ofKind);
    }
  }

  /** What isn't one of ours opens nothing, and is the first to go. */
  private static Kept read(String value) {
    var parts = VALUE.matcher(value == null ? "" : value);
    return parts.matches()
        ? new Kept(Long.parseLong(parts.group(1)), parts.group(2))
        : new Kept(0, null);
  }

  /** Whether it holds nothing for any link. */
  public boolean isEmpty() {
    return kept.values().stream().allMatch(Map::isEmpty);
  }

  @Override
  public String visit(UUID link) {
    return tokenOf(Kind.VISIT, link);
  }

  @Override
  public String remembered(UUID link) {
    return tokenOf(Kind.REMEMBERED, link);
  }

  private String tokenOf(Kind kind, UUID link) {
    var one = link == null ? null : kept.get(kind).get(link);
    return one == null ? null : one.token();
  }

  /** The values of {@code Set-Cookie} with which the browser keeps what the server issued. */
  public List<String> keeping(UUID link, LinkAnswer.Issued issued, Instant now) {
    var all = new ArrayList<String>();
    if (issued.visit() != null) {
      removeOldest(all, Kind.VISIT, link);
      all.add(
          TokenCookie.holding(
              Kind.VISIT.prefix + link, now.getEpochSecond() + "." + issued.visit()));
    }
    if (issued.remembered() != null) {
      removeOldest(all, Kind.REMEMBERED, link);
      all.add(
          TokenCookie.holding(
              Kind.REMEMBERED.prefix + link,
              now.getEpochSecond() + "." + issued.remembered(),
              issued.rememberedFor()));
    }
    return all;
  }

  private void removeOldest(List<String> all, Kind kind, UUID link) {
    var others = new HashMap<>(kept.get(kind));
    others.remove(link);
    others.entrySet().stream()
        .sorted(Comparator.comparingLong(one -> one.getValue().since()))
        .limit(Math.max(0, others.size() - (MOST - 1)))
        .forEach(
            one -> all.add(TokenCookie.holding(kind.prefix + one.getKey(), "", Duration.ZERO)));
  }
}
