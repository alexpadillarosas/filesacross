package com.filesacross.server.testing;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** What an authenticator app does with its key, written apart from the server's own code. */
public record AuthenticatorApp(String key) {

  private static final String LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  public String codeAt(Instant moment) {
    try {
      var mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(secret(), "HmacSHA1"));
      var time = ByteBuffer.allocate(8).putLong(moment.getEpochSecond() / 30).array();
      var hash = ByteBuffer.wrap(mac.doFinal(time));
      var number = hash.getInt(hash.get(19) & 15) & 0x7fffffff;
      return KnownSecrets.remember(String.format("%06d", number % 1_000_000));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private byte[] secret() {
    var bytes = ByteBuffer.allocate(key.length() * 5 / 8);
    var waiting = 0;
    var bits = 0;
    for (var letter : key.toCharArray()) {
      waiting = (waiting << 5 | LETTERS.indexOf(letter)) & 0xfff;
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        bytes.put((byte) (waiting >> bits));
      }
    }
    return bytes.array();
  }
}
