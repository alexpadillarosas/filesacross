package com.filesacross.transfers.requests;

import java.util.List;

/**
 * A part of the History of a Request.
 *
 * @param entries the newest first
 * @param hasMore whether there are older ones
 */
public record HistoryPart(List<RequestHistoryEntry> entries, boolean hasMore) {}
