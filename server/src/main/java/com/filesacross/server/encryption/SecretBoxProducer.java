package com.filesacross.server.encryption;

import com.filesacross.core.encryption.SecretBox;
import com.filesacross.server.aws.KmsSecretBox;
import com.filesacross.server.config.Settings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Chooses how authenticator secrets are encrypted. */
class SecretBoxProducer {

  @Produces
  @ApplicationScoped
  SecretBox secretBox(@ConfigProperty(name = "filesacross.authenticator-key") String key) {
    return key.equals(Settings.AWS_KMS)
        ? new KmsSecretBox(KmsSecretBox.SOCKET)
        : new LocalSecretBox(key);
  }
}
