package com.filesacross.transfers.directory;

import com.filesacross.core.gate.PracticeCheck;
import java.util.Set;

/**
 * An entry of the Directory with what the own practice knows about it.
 *
 * @param missingChecks why the own practice can't confirm an address now. Empty when it can
 * @param typedEmail what somebody of the own practice typed when they added the entry, or null.
 *     Nobody confirmed it
 * @param needsSecond whether a call of whoever asks would wait for a second person
 * @param onlySuperAdmin whether no call is enough now, whoever makes it, until the Super Admin has
 *     decided about it
 * @param call the one of the own practice that says most, or null
 */
public record OldPractice(
    DirectoryEntry entry,
    SendingAddress address,
    Set<PracticeCheck> missingChecks,
    String typedEmail,
    boolean needsSecond,
    boolean onlySuperAdmin,
    RecordedCall call) {}
