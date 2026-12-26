package com.filesacross.core.signin;

/** The form in which authenticator apps take a secret (RFC 4648, without padding). */
final class Base32 {

  private static final String LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  private Base32() {}

  static String encode(byte[] bytes) {
    var text = new StringBuilder();
    var waiting = 0;
    var bits = 0;
    for (var one : bytes) {
      waiting = waiting << 8 | one & 0xff;
      bits += 8;
      while (bits >= 5) {
        bits -= 5;
        text.append(LETTERS.charAt(waiting >> bits & 31));
      }
      waiting &= (1 << bits) - 1;
    }
    if (bits > 0) {
      text.append(LETTERS.charAt(waiting << 5 - bits & 31));
    }
    return text.toString();
  }
}
