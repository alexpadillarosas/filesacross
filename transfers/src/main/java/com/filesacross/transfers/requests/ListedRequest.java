package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One Request in short form.
 *
 * @param pack what one signature is for, which can hold more Requests
 * @param patient only the name
 * @param namedAs the entry that the Signed Form names, when it was merged with that of the Old
 *     Practice afterwards, or null
 * @param status null when only a later release knows it
 * @param reason why it was closed, or null, also as above
 * @param since when it got its status
 * @param days since then, by the calendar of the practice
 * @param appointment or null
 * @param isUrgent whether somebody chose that, the last time that it was sent
 * @param isAboutToLeave whether somebody pressed "Send" and it hasn't left
 * @param email what is known of the newest email, only while it is sent and nobody opened it, or
 *     null
 * @param isLocked whether its link was locked after too many wrong codes
 * @param isOnHold whether its link waits for a decision about the Old Practice. Never whose
 * @param hasNotes whether somebody of the practice wrote one that is still there
 * @param addressNews what became of the address, or null when it is still right
 * @param isToSendAgain whether the address is right now, and only somebody must send it again.
 *     Never when something else is missing too
 * @param isTwice whether another Request of the same form is for the same Old Practice, so that
 *     Staff must close one of them
 * @param pausedUntil the day at the Old Practice on which its reminders go on, or null when they
 *     aren't paused. Never why
 * @param askedOn the day on which the Old Practice wants to be reminded, or null once that is done
 * @param linkEndsOn the day at the practice on which the time of its link is over, or null as long
 *     as the practice isn't told of it: see {@link LinkDeadlines}
 * @param isLinkOver whether that moment has come, so that the Request closes soon. Not while the
 *     Old Practice still finishes
 * @param newestRound the number of the last time that something arrived, only while the practice
 *     has it and nobody confirmed it. Otherwise 0
 * @param addedAt when the missing files were sent that are being checked now, or null
 * @param needs what it needs from whoever asks. Another person can see something else
 */
public record ListedRequest(
    UUID id,
    UUID pack,
    String reference,
    String patient,
    DirectoryEntry oldPractice,
    DirectoryEntry namedAs,
    Status status,
    ClosedReason reason,
    Instant since,
    long days,
    Instant createdAt,
    LocalDate appointment,
    boolean isUrgent,
    boolean isAboutToLeave,
    EmailState email,
    boolean isLocked,
    boolean isOnHold,
    boolean hasNotes,
    AddressNews addressNews,
    boolean isToSendAgain,
    boolean isTwice,
    LocalDate pausedUntil,
    LocalDate askedOn,
    LocalDate linkEndsOn,
    boolean isLinkOver,
    int newestRound,
    Instant addedAt,
    Needs needs) {}
