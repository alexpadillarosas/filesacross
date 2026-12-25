package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One Request in short form.
 *
 * @param patient only the name
 * @param status null when only a later release knows it
 * @param reason why it was closed, or null, also as above
 * @param since when it got its status
 * @param days since then, by the calendar of the practice
 * @param appointment or null
 */
public record ListedRequest(
    UUID id,
    String reference,
    String patient,
    DirectoryEntry oldPractice,
    Status status,
    ClosedReason reason,
    Instant since,
    long days,
    LocalDate appointment) {}
