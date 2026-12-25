package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.signin.PasskeyChallenges.Purpose;
import com.filesacross.core.signin.PasskeyCheck.CopiedException;
import com.filesacross.core.signin.PasskeyCheck.Made;
import com.filesacross.core.signin.PasskeyCheck.NewPasskey;
import com.filesacross.core.signin.PasskeyCheck.PasskeyAnswer;
import com.filesacross.core.signin.PasskeyTable.Stored;
import com.filesacross.core.signin.Passkeys.Question;
import com.filesacross.core.signin.SignIn.Reason;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Makes the questions for a browser and its passkeys, and judges the answers. Judging uses up the
 * question at once, in a transaction of its own, so the same answer never counts twice.
 */
@ApplicationScoped
class PasskeyProofs {

  /**
   * An answer of a passkey, judged. It counts only once {@link PasskeyTable#use} has counted it.
   *
   * @param asked whether this browser had an open question of this kind. Without one no answer can
   *     be right, so nobody can try anything, and it isn't a wrong try
   * @param passkey the stored one that the answer names, or null
   * @param target what the question was about, or null
   * @param problem null when everything is right
   */
  record Judged(boolean asked, Stored passkey, long counter, UUID target, Reason problem) {}

  private final Transactions transactions;
  private final PasskeyCheck check;
  private final Clock clock;

  PasskeyProofs(Transactions transactions, PasskeyCheck check, Clock clock) {
    this.transactions = transactions;
    this.check = check;
    this.clock = clock;
  }

  Question question(PasskeyChallenges.Made challenge, List<Stored> allowed) {
    return new Question(
        challenge.challenge(),
        check.address(),
        allowed.stream().map(one -> PasskeyCheck.text(one.credentialId())).toList(),
        challenge.length().toSeconds());
  }

  String address() {
    return check.address();
  }

  /** A new passkey, or nothing when the answer isn't for the question of this browser. */
  Optional<Made> made(byte[] holder, NewPasskey answer) {
    return take(holder, Purpose.ADD).flatMap(taken -> check.made(taken.challenge(), answer));
  }

  Judged judge(byte[] holder, Purpose purpose, PasskeyAnswer answer) {
    var taken = take(holder, purpose);
    if (taken.isEmpty()) {
      return new Judged(false, null, 0, null, Reason.WRONG_PASSKEY);
    }
    var target = taken.get().passkey();
    var passkey =
        PasskeyCheck.bytes(answer.credential())
            .flatMap(credential ->
                transactions.run(
                    PracticeScope.PLATFORM,
                    connection -> PasskeyTable.find(connection, credential)))
            .orElse(null);
    var handle = answer.userHandle();
    var namesOwner = handle != null && !handle.isEmpty();
    if (passkey == null || namesOwner && !PasskeyCheck.isHandleOf(passkey.person(), handle)) {
      return new Judged(true, passkey, 0, target, Reason.WRONG_PASSKEY);
    }
    try {
      var counter = check.used(taken.get().challenge(), passkey, answer);
      if (counter.isEmpty()) {
        return new Judged(true, passkey, 0, target, Reason.WRONG_PASSKEY);
      }
      // The page for signing in names no passkey, so there the device must say whose it is. One
      // that can't would be useless later, so it counts nowhere.
      var problem = namesOwner ? null : Reason.PASSKEY_WITHOUT_OWNER;
      return new Judged(true, passkey, counter.get(), target, problem);
    } catch (CopiedException e) {
      return new Judged(true, passkey, 0, target, Reason.PASSKEY_COPIED);
    }
  }

  private Optional<PasskeyChallenges.Taken> take(byte[] holder, Purpose purpose) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> PasskeyChallenges.take(connection, holder, purpose, clock.instant()));
  }
}
