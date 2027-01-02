package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.UUID;

/**
 * An entry that waits for the Super Admin, with what only the Super Admin may know. It never says
 * whether anybody has a Request for it, or how many.
 *
 * @param practice that added it
 * @param addedBy the name of the person, or null without one
 * @param typedEmail what that person typed, or null. Nobody confirmed it
 * @param isUnusual whether its name or suburb has unusual letters or words. Then it can wait
 *     without looking like any other
 * @param hasTooManyWords whether they are too long to compare. As above
 */
public record WaitingEntry(
    DirectoryEntry entry,
    UUID practice,
    String practiceName,
    String addedBy,
    Instant addedAt,
    String typedEmail,
    boolean isUnusual,
    boolean hasTooManyWords) {}
