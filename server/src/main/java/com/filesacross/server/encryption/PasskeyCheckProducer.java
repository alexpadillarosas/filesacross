package com.filesacross.server.encryption;

import com.filesacross.core.signin.PasskeyCheck;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * A passkey works only at the address of the staff app, and nowhere else. config/Settings.java
 * refuses to start production with an address on this computer.
 */
class PasskeyCheckProducer {

  @Produces
  @Singleton
  PasskeyCheck passkeyCheck(@ConfigProperty(name = "filesacross.staff-origin") String origin) {
    return new PasskeyCheck(origin);
  }
}
