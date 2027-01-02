package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.UUID;

/**
 * One Request as the Super Admin finds it. Nothing about its Patient.
 *
 * @param oldPractice or null while only a visitor has typed one, in words of a stranger
 * @param status null when only a later release knows it
 * @param sentAt for the first time, or null
 */
public record SupportRequest(
    UUID id,
    String reference,
    String newPractice,
    String oldPractice,
    Status status,
    Instant since,
    Instant madeAt,
    Instant sentAt) {}
