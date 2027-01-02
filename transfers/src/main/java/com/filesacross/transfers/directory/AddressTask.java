package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.UUID;

/**
 * A call or a proposal of somebody else of the practice that waits for a second person. It never
 * says whose it is.
 *
 * @param id of the call or the proposal
 * @param since when that was
 */
public record AddressTask(UUID id, DirectoryEntry entry, Instant since) {}
