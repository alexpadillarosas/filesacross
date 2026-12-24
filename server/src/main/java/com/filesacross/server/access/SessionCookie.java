package com.filesacross.server.access;

import jakarta.ws.rs.core.Cookie;
import java.util.Map;

/**
 * The cookie that holds the token of a session. Because of {@code __Host-}, browsers accept it only
 * over HTTPS (or on this computer), from this address itself and for all of its paths. Without an
 * age, the browser forgets it when it closes. The server decides when the session ends.
 */
public final class SessionCookie {

  public static final String NAME = "__Host-session";

  /** Our own tokens have 43 characters. */
  private static final int LONGEST = 100;

  private SessionCookie() {}

  /** The token, or null. */
  public static String tokenIn(Map<String, Cookie> cookies) {
    var cookie = cookies.get(NAME);
    return cookie == null || cookie.getValue() == null || cookie.getValue().length() > LONGEST
        ? null
        : cookie.getValue();
  }

  /** The value of {@code Set-Cookie}, for a new session. */
  public static String holding(String token) {
    return cookie(token);
  }

  /** The value of {@code Set-Cookie} with which the browser forgets the session. */
  public static String removed() {
    return cookie("") + "; Max-Age=0";
  }

  // Written here, because the framework's own cookies also get a "Version", which browsers don't
  // know.
  private static String cookie(String value) {
    return NAME + "=" + value + "; Path=/; Secure; HttpOnly; SameSite=Strict";
  }
}
