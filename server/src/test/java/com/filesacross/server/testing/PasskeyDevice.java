package com.filesacross.server.testing;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A device with one passkey, and the browser beside it, written by hand from the WebAuthn standard.
 * So the library of the server is checked against something else than itself.
 */
public final class PasskeyDevice {

  private static final int PRESENT = 1;
  private static final int OWNER_CHECKED = 4;
  private static final int CAN_BE_COPIED = 8;
  private static final int WAS_COPIED = 16;
  private static final int NEW_KEY = 64;

  /** What it does wrong, each time until {@link #isRight}. */
  public enum Mistake {
    /** The page of a copy of the site, at another address. */
    OTHER_PAGE,
    /** A passkey that was made for another address. */
    OTHER_ADDRESS,
    /** Our page inside another one. */
    INSIDE_ANOTHER_PAGE,
    /** Nobody showed a finger, a face or a PIN. */
    OWNER_NOT_CHECKED,
    NOBODY_PRESENT,
    /** Making instead of using, or the other way round. */
    OTHER_PURPOSE,
    OTHER_SIGNATURE,
    /** It says that it belongs to somebody else. */
    OTHER_OWNER
  }

  private final boolean canBeCopied;
  private final boolean isRsa;
  private final byte[] id = new byte[32];
  private final KeyPair keys;
  private byte[] owner = {};
  private long counter;
  private Mistake mistake;
  private boolean counts = true;
  private boolean saysOwner = true;

  public PasskeyDevice(boolean canBeCopied) {
    this(canBeCopied, false);
  }

  private PasskeyDevice(boolean canBeCopied, boolean isRsa) {
    this.canBeCopied = canBeCopied;
    this.isRsa = isRsa;
    new SecureRandom().nextBytes(id);
    keys = newKeys();
  }

  /** With RS256, as some computers with Windows. */
  public static PasskeyDevice withRsa() {
    return new PasskeyDevice(false, true);
  }

  /** As those of Apple and Google: the counter always stays 0. */
  public PasskeyDevice withoutCounter() {
    counts = false;
    return this;
  }

  /** It never says whose passkey it is, as an old security key. */
  public PasskeyDevice withoutOwner() {
    saysOwner = false;
    return this;
  }

  private KeyPair newKeys() {
    try {
      if (isRsa) {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
      }
      var generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      return generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public PasskeyDevice with(Mistake what) {
    mistake = what;
    return this;
  }

  public PasskeyDevice isRight() {
    mistake = null;
    return this;
  }

  /** As a copy of it that was used less often. */
  public void setCounter(long value) {
    counter = value;
  }

  public String credential() {
    return text(id);
  }

  /** What the browser sends after a question for a new passkey. */
  public Map<String, String> make(Map<String, ?> question) {
    owner = Base64.getUrlDecoder().decode((String) question.get("owner"));
    var data = authenticatorData((String) question.get("address"), NEW_KEY);
    var made = new ByteArrayOutputStream();
    made.write(0xA3); // a map of three
    word(made, "fmt");
    word(made, "none");
    word(made, "attStmt");
    made.write(0xA0);
    word(made, "authData");
    bytes(made, data);
    var type = mistake == Mistake.OTHER_PURPOSE ? "webauthn.get" : "webauthn.create";
    return Map.of(
        "clientData",
        text(clientData(type, (String) question.get("challenge"))),
        "attestation",
        text(made.toByteArray()));
  }

  /** What the browser sends after a question for a passkey. */
  public Map<String, String> use(Map<String, ?> question) {
    if (counts) {
      counter++;
    }
    return answer((String) question.get("challenge"), (String) question.get("address"));
  }

  private Map<String, String> answer(String challenge, String address) {
    var type = mistake == Mistake.OTHER_PURPOSE ? "webauthn.create" : "webauthn.get";
    var client = clientData(type, challenge);
    var data = authenticatorData(address, 0);
    var signed = ByteBuffer.allocate(data.length + 32).put(data).put(sha256(client)).array();
    var key = mistake == Mistake.OTHER_SIGNATURE ? newKeys() : keys;
    var whose = mistake == Mistake.OTHER_OWNER ? new byte[16] : owner;
    var answer = new HashMap<String, String>();
    answer.put("credential", text(id));
    answer.put("clientData", text(client));
    answer.put("authenticatorData", text(data));
    answer.put("signature", text(sign(key, signed)));
    if (saysOwner) {
      answer.put("userHandle", text(whose));
    }
    return answer;
  }

  private byte[] clientData(String type, String challenge) {
    var page = mistake == Mistake.OTHER_PAGE ? "http://app.evil.example" : Sites.STAFF_ORIGIN;
    return "{\"type\":\"%s\",\"challenge\":\"%s\",\"origin\":\"%s\",\"crossOrigin\":%s}"
        .formatted(type, challenge, page, mistake == Mistake.INSIDE_ANOTHER_PAGE)
        .getBytes(StandardCharsets.UTF_8);
  }

  private byte[] authenticatorData(String address, int more) {
    if (!address.equals(URI.create(Sites.STAFF_ORIGIN).getHost())) {
      throw new IllegalStateException("A browser refuses the address of another page");
    }
    var flags = more | PRESENT | OWNER_CHECKED;
    if (mistake == Mistake.OWNER_NOT_CHECKED) {
      flags &= ~OWNER_CHECKED;
    }
    if (mistake == Mistake.NOBODY_PRESENT) {
      flags &= ~PRESENT;
    }
    if (canBeCopied) {
      flags |= CAN_BE_COPIED | WAS_COPIED;
    }
    var data = new ByteArrayOutputStream();
    var madeFor = mistake == Mistake.OTHER_ADDRESS ? "app.evil.example" : address;
    data.writeBytes(sha256(madeFor.getBytes(StandardCharsets.UTF_8)));
    data.write(flags);
    data.writeBytes(ByteBuffer.allocate(4).putInt((int) counter).array());
    if (more == NEW_KEY) {
      data.writeBytes(new byte[16]); // which make of device: it doesn't say
      data.writeBytes(ByteBuffer.allocate(2).putShort((short) id.length).array());
      data.writeBytes(id);
      publicKey(data);
    }
    return data.toByteArray();
  }

  private void publicKey(ByteArrayOutputStream data) {
    if (keys.getPublic() instanceof RSAPublicKey rsa) {
      data.writeBytes(new byte[] {(byte) 0xA4, 1, 3, 3, 0x39, 1, 0, 0x20});
      bytes(data, fixed(rsa.getModulus(), 256));
      data.writeBytes(new byte[] {0x21, 0x43, 1, 0, 1});
      return;
    }
    var point = ((ECPublicKey) keys.getPublic()).getW();
    data.writeBytes(new byte[] {(byte) 0xA5, 1, 2, 3, 0x26, 0x20, 1, 0x21});
    bytes(data, fixed(point.getAffineX(), 32));
    data.write(0x22);
    bytes(data, fixed(point.getAffineY(), 32));
  }

  /** So many bytes, without the sign and with every zero. */
  private static byte[] fixed(BigInteger number, int size) {
    var bytes = number.toByteArray();
    var fixed = new byte[size];
    var length = Math.min(bytes.length, size);
    System.arraycopy(bytes, bytes.length - length, fixed, size - length, length);
    return fixed;
  }

  private static void word(ByteArrayOutputStream to, String word) {
    to.write(0x60 + word.length());
    to.writeBytes(word.getBytes(StandardCharsets.UTF_8));
  }

  private static void bytes(ByteArrayOutputStream to, byte[] bytes) {
    for (var part : bytes.length < 256 ? List.of(0x58) : List.of(0x59, bytes.length >> 8)) {
      to.write(part);
    }
    to.write(bytes.length);
    to.writeBytes(bytes);
  }

  private static byte[] sign(KeyPair key, byte[] what) {
    try {
      var isRsa = key.getPublic() instanceof RSAPublicKey;
      var signature = Signature.getInstance(isRsa ? "SHA256withRSA" : "SHA256withECDSA");
      signature.initSign(key.getPrivate());
      signature.update(what);
      return signature.sign();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String text(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
