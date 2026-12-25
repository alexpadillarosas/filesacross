package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.util.UUID;

/**
 * One that was there before. It says nothing about the Patient.
 *
 * @param pack the SigningPack that it belongs to
 */
public record ExistingRequest(
    UUID id, UUID pack, String reference, DirectoryEntry oldPractice, Instant preparedAt) {}
