package com.filesacross.core.signin;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Role;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.signin.Accounts.Finished;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Takes the place of an account that doesn't exist. Nobody knows its password. Made once. */
final class Nobody {

  private final SecretBox secretBox;
  private final Passwords passwords;
  private final Clock clock;
  private final Duration longestWait;
  private final ReentrantLock lock = new ReentrantLock();
  private Finished account;

  Nobody(SecretBox secretBox, Passwords passwords, Clock clock, Duration longestWait) {
    this.secretBox = secretBox;
    this.passwords = passwords;
    this.clock = clock;
    this.longestWait = longestWait;
  }

  /** While the first one makes it, the others wait, but not for long. */
  Finished get() {
    try {
      if (!lock.tryLock(longestWait.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new TemporarilyUnavailableException("The first sign-in takes too long");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while waiting", e);
    }
    try {
      if (account == null) {
        var id = Ids.next(clock.instant());
        account =
            new Finished(
                id,
                Role.SUPER_ADMIN,
                passwords.hash(SecretToken.next()),
                secretBox.close(SecretToken.randomBytes(AuthenticatorCodes.SECRET_BYTES), id));
      }
      return account;
    } finally {
      lock.unlock();
    }
  }
}
