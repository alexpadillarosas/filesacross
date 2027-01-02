package com.filesacross.core.encryption;

import java.util.UUID;

/**
 * Encrypts small secrets that the system must be able to read again, such as the secret of an
 * authenticator app. The key never lies beside them in the database. May call another service, so
 * never use it inside a transaction.
 */
public interface SecretBox {

  /**
   * @param owner whose secret it is. It can be opened only for the same owner
   */
  byte[] close(byte[] secret, UUID owner);

  /**
   * @throws com.filesacross.core.TemporarilyUnavailableException when it can't be opened now
   */
  byte[] open(byte[] closed, UUID owner);
}
