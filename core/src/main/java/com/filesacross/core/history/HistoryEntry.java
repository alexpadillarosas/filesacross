package com.filesacross.core.history;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One entry as it is read, with those details that an entry about a piece of work can have.
 *
 * @param type a {@link HistoryEvent}, or one that only a later release knows
 * @param actor null for a kind that only a later release knows
 * @param isOfPractice whether it was a person of the practice, also one who left
 * @param actorName as it is now, also of somebody who left. Null when there is none
 * @param oldStatus or null
 * @param newStatus or null
 * @param reason or null
 * @param method how it was done, or null
 * @param device on which, or null
 * @param signer which kind of person signed something, or null
 * @param choice what somebody chose from a short list as the reason, or null
 * @param oldPrivatePersonCheck with what the details of a private person had been compared, or null
 * @param newPrivatePersonCheck with what they are compared since then, or null
 * @param wrongTries how many, or null
 * @param files how many, or null
 * @param oldDeadline the last day for something, or null
 * @param newDeadline the last day since then, or null
 * @param number which one of several that come one after the other, or null
 * @param round of what came at different times, which time, or null
 * @param changed which parts, or empty
 */
public record HistoryEntry(
    UUID id,
    String type,
    Instant at,
    Actor.Kind actor,
    boolean isOfPractice,
    String actorName,
    String oldStatus,
    String newStatus,
    String reason,
    String method,
    String device,
    String signer,
    String choice,
    String oldPrivatePersonCheck,
    String newPrivatePersonCheck,
    Integer wrongTries,
    Integer files,
    LocalDate oldDeadline,
    LocalDate newDeadline,
    Integer number,
    Integer round,
    List<String> changed) {}
