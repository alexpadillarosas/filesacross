package com.filesacross.server.encryption;

import com.filesacross.core.encryption.SecretBox;
import com.filesacross.server.aws.KmsSecretBox;
import com.filesacross.server.config.Settings;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Chooses how authenticator secrets are encrypted. */
class SecretBoxProducer {

  @Produces
  @Singleton
  SecretBox secretBox(@ConfigProperty(name = "filesacross.authenticator-key") String key) {
    return key.equals(Settings.AWS_KMS)
        ? new KmsSecretBox(KmsSecretBox.SOCKET)
        : new LocalSecretBox(key);
  }
}
