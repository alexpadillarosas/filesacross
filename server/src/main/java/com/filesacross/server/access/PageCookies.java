package com.filesacross.server.access;

import com.filesacross.core.pages.PublicPages;
import jakarta.ws.rs.core.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What a browser holds for the public pages that it has open. Each page has a cookie of its own, as
 * in {@link LinkCookies}, and each opening gives it a new token. The browser forgets it when it
 * closes.
 */
public final class PageCookies implements PublicPages.Browser {

  private final CookiesById visits;

  public PageCookies(Map<String, Cookie> cookies) {
    visits = new CookiesById("__Host-page-visit-", cookies);
  }

  @Override
  public String token(UUID page) {
    return visits.token(page);
  }

  /** The values of {@code Set-Cookie} with which the browser keeps what the server issued. */
  public List<String> keeping(PublicPages.Opened opened, Instant now) {
    return visits.keeping(opened.shown().page(), opened.token(), null, now);
  }
}
