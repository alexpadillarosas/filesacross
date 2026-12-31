package com.filesacross.transfers.directory;

import com.filesacross.core.gate.PracticeCheck;
import java.util.Set;

/**
 * An entry of the Directory with what the own practice knows about it.
 *
 * @param staying the entry to use instead, when this one was merged with it, or null
 * @param isChangeProposed whether somebody wants to replace the address, in whatever practice. The
 *     address itself says that only when nothing worse is to say about it
 * @param missingChecks why the own practice can't confirm an address now. Empty when it can
 * @param typedEmail what somebody of the own practice typed when they added the entry, or null.
 *     Nobody confirmed it
 * @param needsSecond whether a call of whoever asks would wait for a second person
 * @param onlySuperAdmin whether no call is enough now, whoever makes it, until the Super Admin has
 *     decided about it
 * @param call the one of the own practice that says most, or null
 * @param change the proposal of the own practice to replace the address that waits, or else its
 *     newest one, or null. Of another practice, only isChangeProposed says that there is one
 */
public record OldPractice(
    DirectoryEntry entry,
    DirectoryEntry staying,
    SendingAddress address,
    boolean isChangeProposed,
    Set<PracticeCheck> missingChecks,
    String typedEmail,
    boolean needsSecond,
    boolean onlySuperAdmin,
    RecordedCall call,
    ProposedChange change) {

  OldPractice withChange(ProposedChange other) {
    return new OldPractice(
        entry,
        staying,
        address,
        isChangeProposed,
        missingChecks,
        typedEmail,
        needsSecond,
        onlySuperAdmin,
        call,
        other);
  }
}
