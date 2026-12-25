package com.filesacross.transfers.requests;

import java.time.Instant;

/**
 * One Request with everything that its page shows.
 *
 * @param pack with what the Patient signs, and the other Requests of the same signature
 * @param since when it got its status
 * @param days since then, by the calendar of the practice
 * @param history the first part
 */
public record OpenedRequest(
    SigningPack.Request request, SigningPack pack, Instant since, long days, HistoryPart history) {}
