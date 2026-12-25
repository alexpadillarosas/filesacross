package com.filesacross.core.signin;

import com.webauthn4j.WebAuthnManager;
import com.webauthn4j.converter.AttestedCredentialDataConverter;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.credential.CredentialRecordImpl;
import com.webauthn4j.data.AuthenticationParameters;
import com.webauthn4j.data.AuthenticationRequest;
import com.webauthn4j.data.PublicKeyCredentialParameters;
import com.webauthn4j.data.PublicKeyCredentialType;
import com.webauthn4j.data.RegistrationParameters;
import com.webauthn4j.data.RegistrationRequest;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.attestation.statement.NoneAttestationStatement;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;
import com.webauthn4j.verifier.exception.MaliciousCounterValueException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Checks what a passkey signed, with the library webauthn4j. The library checks that it was signed
 * for exactly this web address and this challenge, that the device checked its owner by
 * fingerprint, face or PIN, the signature, and that the counter of the device went up. Who owns the
 * passkey, and that a challenge works once, is checked by {@link PasskeyProofs}.
 */
public final class PasskeyCheck {

  /** ES256 and RS256. Every device that makes passkeys has one of them. */
  static final List<Integer> ALGORITHMS = List.of(-7, -257);

  /** Far more than any device sends. */
  private static final int LONGEST = 50_000;

  /**
   * What a browser sends when a passkey was made. Each text is Base64 for web addresses, or null.
   *
   * @param clientData what the browser says about the page and the challenge
   * @param attestation what the device made, with its public key
   */
  public record NewPasskey(String clientData, String attestation) {}

  /**
   * What a browser sends when a passkey was used. Each text is Base64 for web addresses, or null.
   *
   * @param credential which passkey
   * @param clientData what the browser says about the page and the challenge
   * @param authenticatorData what the device says
   * @param signature over both
   * @param userHandle whose passkey the device says it is
   */
  public record PasskeyAnswer(
      String credential,
      String clientData,
      String authenticatorData,
      String signature,
      String userHandle) {}

  /**
   * A new one that is as it must be.
   *
   * @param publicKey in the form that {@link #used} reads again
   */
  record Made(byte[] credentialId, byte[] publicKey, long counter, boolean canBeCopied) {}

  /** The counter of a device didn't go up, so there may be a second one with the same key. */
  static final class CopiedException extends Exception {
    private static final long serialVersionUID = 1L;
  }

  private final Origin origin;
  private final String address;
  private final WebAuthnManager manager;
  private final AttestedCredentialDataConverter keys;

  /**
   * @param origin of the staff app, the only page where a passkey works
   */
  public PasskeyCheck(String origin) {
    this.origin = Origin.create(origin);
    this.address = URI.create(origin).getHost();
    var converter = new ObjectConverter();
    // Which make of device it is doesn't matter, so nobody is asked to prove it.
    this.manager = WebAuthnManager.createNonStrictWebAuthnManager(converter);
    this.keys = new AttestedCredentialDataConverter(converter);
  }

  /** The web address that every passkey is made for, without "https://". */
  String address() {
    return address;
  }

  /** Nothing when anything isn't as it must be. */
  Optional<Made> made(byte[] challenge, NewPasskey answer) {
    try {
      var data =
          manager.verify(
              new RegistrationRequest(
                  bytes(answer.attestation()).orElseThrow(),
                  bytes(answer.clientData()).orElseThrow()),
              new RegistrationParameters(
                  server(challenge),
                  ALGORITHMS.stream()
                      .map(algorithm ->
                          new PublicKeyCredentialParameters(
                              PublicKeyCredentialType.PUBLIC_KEY,
                              COSEAlgorithmIdentifier.create(algorithm)))
                      .toList(),
                  true));
      var device = data.getAttestationObject().getAuthenticatorData();
      var key = device.getAttestedCredentialData();
      return Optional.of(
          new Made(
              key.getCredentialId(), keys.convert(key), device.getSignCount(), device.isFlagBE()));
    } catch (RuntimeException e) {
      // Anybody can send anything here. Whatever the library can't read isn't a passkey.
      return Optional.empty();
    }
  }

  /**
   * Gives the new counter, or nothing when anything isn't as it must be.
   *
   * @param passkey the stored one that the answer names
   */
  Optional<Long> used(byte[] challenge, PasskeyTable.Stored passkey, PasskeyAnswer answer)
      throws CopiedException {
    try {
      var record =
          new CredentialRecordImpl(
              new NoneAttestationStatement(),
              true,
              passkey.canBeCopied(),
              null,
              passkey.counter(),
              keys.convert(ByteBuffer.wrap(passkey.publicKey())),
              null,
              null,
              null,
              null);
      var data =
          manager.verify(
              new AuthenticationRequest(
                  passkey.credentialId(),
                  bytes(answer.authenticatorData()).orElseThrow(),
                  bytes(answer.clientData()).orElseThrow(),
                  bytes(answer.signature()).orElseThrow()),
              new AuthenticationParameters(
                  server(challenge), record, List.of(passkey.credentialId()), true));
      return Optional.of(data.getAuthenticatorData().getSignCount());
    } catch (MaliciousCounterValueException e) {
      throw new CopiedException();
    } catch (RuntimeException e) {
      return Optional.empty();
    }
  }

  private ServerProperty server(byte[] challenge) {
    return ServerProperty.builder()
        .origin(origin)
        .rpId(address)
        .challenge(new DefaultChallenge(challenge))
        .build();
  }

  /** What the device keeps about the owner of a passkey: the ID, which says nothing by itself. */
  static byte[] handleOf(UUID person) {
    return ByteBuffer.allocate(16)
        .putLong(person.getMostSignificantBits())
        .putLong(person.getLeastSignificantBits())
        .array();
  }

  static boolean isHandleOf(UUID person, String handle) {
    return bytes(handle).filter(given -> Arrays.equals(given, handleOf(person))).isPresent();
  }

  static String text(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** Nothing when it is missing, empty, too long or no Base64. */
  static Optional<byte[]> bytes(String text) {
    if (text == null || text.isEmpty() || text.length() > LONGEST) {
      return Optional.empty();
    }
    try {
      return Optional.of(Base64.getUrlDecoder().decode(text));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
