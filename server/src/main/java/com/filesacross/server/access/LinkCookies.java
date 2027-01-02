package com.filesacross.server.access;

import com.filesacross.transfers.requests.LinkAnswer;
import com.filesacross.transfers.requests.RequestLinks;
import jakarta.ws.rs.core.Cookie;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What a browser holds for Upload Links: one cookie for each link that it has open, and one for
 * each that needs no code there, as {@link CookiesById} does it.
 */
public final class LinkCookies implements RequestLinks.Browser {

  /** Of each kind. */
  static final int MOST = CookiesById.MOST;

  private final CookiesById visits;
  private final CookiesById remembered;

  public LinkCookies(Map<String, Cookie> cookies) {
    visits = new CookiesById("__Host-link-visit-", cookies);
    remembered = new CookiesById("__Host-link-remembered-", cookies);
  }

  /** Whether it holds nothing for any link. */
  public boolean isEmpty() {
    return visits.isEmpty() && remembered.isEmpty();
  }

  @Override
  public String visit(UUID link) {
    return visits.token(link);
  }

  @Override
  public String remembered(UUID link) {
    return remembered.token(link);
  }

  /** The values of {@code Set-Cookie} with which the browser keeps what the server issued. */
  public List<String> keeping(UUID link, LinkAnswer.Issued issued, Instant now) {
    var all = new ArrayList<String>();
    if (issued.visit() != null) {
      all.addAll(visits.keeping(link, issued.visit(), null, now));
    }
    if (issued.remembered() != null) {
      all.addAll(remembered.keeping(link, issued.remembered(), issued.rememberedFor(), now));
    }
    return all;
  }
}
