package com.filesacross.core.access;

import com.filesacross.core.TemporarilyUnavailableException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The secret keys that make the token of an Upload Link out of the ID of its grant. They stand in
 * no database, so whoever reads one can't make a link. The server can, whenever it sends the same
 * link again.
 */
public final class LinkKeys {

  /** For 256 random bits out of letters and digits. */
  public static final int SHORTEST = 43;

  private static final String ALGORITHM = "HmacSHA256";

  private final int current;
  private final Map<Integer, String> keys;

  /**
   * @param version of the key for new links. The next key has the next number
   * @param key for new links
   * @param before the key with the number before, for emails that still wait with it, or null
   */
  public LinkKeys(int version, String key, String before) {
    if (version < 1 || key == null || key.isBlank()) {
      throw new IllegalArgumentException("There is no key for Upload Links");
    }
    this.current = version;
    this.keys =
        before == null || before.isBlank()
            ? Map.of(version, key)
            : Map.of(version, key, version - 1, before);
  }

  int current() {
    return current;
  }

  boolean has(int version) {
    return keys.containsKey(version);
  }

  /**
   * The same each time.
   *
   * @throws TemporarilyUnavailableException when this server doesn't have that key
   */
  String token(UUID grant, int version) {
    var key = keys.get(version);
    if (key == null) {
      throw new TemporarilyUnavailableException("The key for this Upload Link isn't here");
    }
    try {
      var mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), ALGORITHM));
      var token = mac.doFinal(("upload " + grant).getBytes(StandardCharsets.US_ASCII));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException(e); // every Java has it, and accepts every such key
    }
  }

  /** Never the keys. */
  @Override
  public String toString() {
    return "LinkKeys " + keys.keySet();
  }
}
