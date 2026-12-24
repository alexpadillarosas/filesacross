package com.filesacross.core.signin;

import com.filesacross.core.TemporarilyUnavailableException;
import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/**
 * For passwords, and for codes that are short enough to be guessed from a faster hash. Argon2id
 * with the values that OWASP recommends: 19 MiB of memory, 2 rounds, 1 lane. Each hash keeps the
 * values it was made with, so they can be raised later.
 */
@ApplicationScoped
public class Passwords {

  public static final int SHORTEST = 12;

  /** OWASP asks for at least 64. Longer input is refused before any work is done. */
  public static final int LONGEST = 128;

  private static final int MEMORY = 19_456;
  private static final int ROUNDS = 2;
  private static final int LANES = 1;
  private static final int SALT_BYTES = 16;
  private static final int HASH_BYTES = 32;
  private static final Pattern STORED =
      Pattern.compile(
          "\\$argon2id\\$v=19\\$m=(\\d{1,7}),t=(\\d{1,3}),p=(\\d{1,2})\\$([\\w+/-]+)\\$([\\w+/-]+)");

  /** Each needs 19 MiB, so more at once could use up the server's memory. The others wait. */
  private static final int AT_ONCE = 3;

  private final Semaphore places = new Semaphore(AT_ONCE, true);
  private final Duration longestWait;

  public Passwords() {
    this(Duration.ofSeconds(10));
  }

  Passwords(Duration longestWait) {
    this.longestWait = longestWait;
  }

  /** Counted as a person does: an emoji or an accented letter is one. */
  static int lengthOf(String password) {
    return normal(password).codePointCount(0, normal(password).length());
  }

  static boolean isTooShort(String password) {
    return lengthOf(password) < SHORTEST;
  }

  static boolean isTooLong(String password) {
    // The first check is cheap, and nothing that long can become short enough.
    return password.length() > 8 * LONGEST || lengthOf(password) > LONGEST;
  }

  /** Whether two typed ones are the same, whatever the keyboard made of their letters. */
  static boolean areSame(String one, String other) {
    return normal(one).equals(normal(other));
  }

  public String hash(String password) {
    var salt = SecretToken.randomBytes(SALT_BYTES);
    var hash = withPlace(() -> argon2(password, salt, MEMORY, ROUNDS, LANES, HASH_BYTES));
    var base64 = Base64.getEncoder().withoutPadding();
    return "$argon2id$v=19$m=%d,t=%d,p=%d$%s$%s"
        .formatted(MEMORY, ROUNDS, LANES, base64.encodeToString(salt), base64.encodeToString(hash));
  }

  public boolean matches(String password, String stored) {
    var parts = STORED.matcher(stored);
    if (!parts.matches()) {
      throw new IllegalStateException("A stored password has an unknown form");
    }
    var expected = Base64.getDecoder().decode(parts.group(5));
    var actual =
        withPlace(() ->
            argon2(
                password,
                Base64.getDecoder().decode(parts.group(4)),
                Integer.parseInt(parts.group(1)),
                Integer.parseInt(parts.group(2)),
                Integer.parseInt(parts.group(3)),
                expected.length));
    return MessageDigest.isEqual(expected, actual);
  }

  <T> T withPlace(Supplier<T> work) {
    try {
      if (!places.tryAcquire(longestWait.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new TemporarilyUnavailableException("Too many passwords are being checked");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while waiting", e);
    }
    try {
      return work.get();
    } finally {
      places.release();
    }
  }

  private static byte[] argon2(
      String password, byte[] salt, int memory, int rounds, int lanes, int length) {
    var generator = new Argon2BytesGenerator();
    generator.init(
        new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(memory)
            .withIterations(rounds)
            .withParallelism(lanes)
            .withSalt(salt)
            .build());
    var hash = new byte[length];
    generator.generateBytes(normal(password).getBytes(StandardCharsets.UTF_8), hash);
    return hash;
  }

  /** The same letters can be typed in two forms, depending on the keyboard. */
  private static String normal(String password) {
    return Normalizer.normalize(password, Normalizer.Form.NFC);
  }
}
