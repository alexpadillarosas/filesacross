package com.filesacross.core.signin;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Locale;
import java.util.OptionalLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The codes of an authenticator app (TOTP, RFC 6238): 6 digits, a new one every 30 seconds, and
 * SHA-1, the only kind that every app supports. As OWASP advises, the current code and the one
 * before it are accepted.
 */
final class AuthenticatorCodes {

  /** 160 bits, as RFC 4226 recommends. */
  static final int SECRET_BYTES = 20;

  static final int SECONDS = 30;
  private static final int DIGITS = 1_000_000;
  private static final int STEPS_BACK = 1;

  private AuthenticatorCodes() {}

  /**
   * Which step a typed code belongs to, or nothing when it is wrong. Always does the same work.
   *
   * @param typed can be null
   */
  static OptionalLong stepOf(String typed, byte[] secret, Instant now) {
    var code = typed == null || typed.length() > 20 ? "" : typed.replaceAll("\\s", "");
    var current = now.getEpochSecond() / SECONDS;
    var found = OptionalLong.empty();
    for (var step = current - STEPS_BACK; step <= current; step++) {
      if (MessageDigest.isEqual(ascii(code), ascii(codeAt(secret, step)))) {
        found = OptionalLong.of(step);
      }
    }
    return found;
  }

  static String codeAt(byte[] secret, long step) {
    try {
      var mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(secret, "HmacSHA1"));
      var hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
      var start = hash[hash.length - 1] & 0xf;
      var number = ByteBuffer.wrap(hash, start, Integer.BYTES).getInt() & Integer.MAX_VALUE;
      return String.format(Locale.ROOT, "%06d", number % DIGITS);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }

  private static byte[] ascii(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
