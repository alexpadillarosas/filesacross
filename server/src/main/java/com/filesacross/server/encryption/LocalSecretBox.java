package com.filesacross.server.encryption;

import com.filesacross.core.encryption.SecretBox;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts with a key from the environment (AES-256-GCM), for development and tests. Production
 * refuses such a key, and uses {@link com.filesacross.server.aws.KmsSecretBox}.
 */
public class LocalSecretBox implements SecretBox {

  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecureRandom random = new SecureRandom();
  private final SecretKeySpec key;

  public LocalSecretBox(String key) {
    try {
      this.key =
          new SecretKeySpec(
              MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)),
              "AES");
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }

  @Override
  public byte[] close(byte[] secret, UUID owner) {
    var nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    var closed = run(Cipher.ENCRYPT_MODE, nonce, owner, secret, 0);
    return ByteBuffer.allocate(NONCE_BYTES + closed.length).put(nonce).put(closed).array();
  }

  @Override
  public byte[] open(byte[] closed, UUID owner) {
    return run(Cipher.DECRYPT_MODE, closed, owner, closed, NONCE_BYTES);
  }

  /** The nonce is at the beginning of its array. */
  private byte[] run(int mode, byte[] nonce, UUID owner, byte[] input, int start) {
    try {
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce, 0, NONCE_BYTES));
      cipher.updateAAD(owner.toString().getBytes(StandardCharsets.UTF_8));
      return cipher.doFinal(input, start, input.length - start);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("The secret can't be read with this key", e);
    }
  }
}
