package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.UUID;

/**
 * That Staff saw who signed for the Patient, and why that person may.
 *
 * @param version goes up with each correction, so that an older page is noticed
 * @param seen in words, and never with the number of a document
 * @param byName as it is now, or null when there is none
 */
public record SignerCheck(int version, String seen, UUID by, String byName, Instant at) {}
