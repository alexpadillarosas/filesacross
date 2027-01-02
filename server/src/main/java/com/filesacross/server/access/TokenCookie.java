package com.filesacross.server.access;

import jakarta.ws.rs.core.Cookie;
import java.time.Duration;
import java.util.Map;

/**
 * The cookies that hold a secret token. Because of {@code __Host-}, browsers accept them only over
 * HTTPS (or on this computer), from this address itself and for all of its paths. No script can
 * read them. The server decides when each one ends, whatever the browser does.
 */
public enum TokenCookie {
  /** Without an age, so the browser forgets it when it closes. */
  SESSION("__Host-session"),
  /** Makes the authenticator code needless on this computer, but never the password. */
  COMPUTER("__Host-computer"),
  /**
   * What a visitor opened with a code, only at the address of the visitors. As for a session, the
   * browser forgets it when it closes. No answer removes it, because a late one could remove a
   * newer one. Its token is worth nothing once the server has ended it.
   */
  VISITOR("__Host-visitor"),
  /**
   * Only tells one browser from another when wrong codes for Upload Links are counted. It opens
   * nothing: see {@link LinkCookies} for those that do.
   */
  LINK_BROWSER("__Host-link-browser"),
  /** For one sign-in with a passkey: only this browser can answer its question. */
  PASSKEY("__Host-passkey"),
  /** After opening a link that sets up passkeys: only this browser can go on. */
  SET_UP("__Host-set-up");

  /** Our own tokens have at most 80 characters. */
  private static final int LONGEST = 100;

  private final String cookieName;

  TokenCookie(String cookieName) {
    this.cookieName = cookieName;
  }

  /** The token, or null. */
  public String tokenIn(Map<String, Cookie> cookies) {
    var cookie = cookies.get(cookieName);
    return cookie == null || cookie.getValue() == null || cookie.getValue().length() > LONGEST
        ? null
        : cookie.getValue();
  }

  /** The value of {@code Set-Cookie}, until the browser closes. */
  public String holding(String token) {
    return holding(cookieName, token);
  }

  static String holding(String cookieName, String token) {
    // Written here, because the framework's own cookies also get a "Version", which browsers don't
    // know.
    return cookieName + "=" + token + "; Path=/; Secure; HttpOnly; SameSite=Strict";
  }

  /** The value of {@code Set-Cookie}, for a longer time. */
  public String holding(String token, Duration time) {
    return holding(cookieName, token, time);
  }

  static String holding(String cookieName, String token, Duration time) {
    return holding(cookieName, token) + "; Max-Age=" + time.toSeconds();
  }

  /** The value of {@code Set-Cookie} with which the browser forgets the token. */
  public String removed() {
    return holding("", Duration.ZERO);
  }
}
