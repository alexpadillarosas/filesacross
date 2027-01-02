package com.filesacross.core.history;

import java.time.Instant;
import java.util.UUID;

/**
 * One entry about the Super Admin acting in a practice. Only the platform can read these.
 *
 * @param type one of the {@link HistoryEvent}s about it
 * @param practiceName as it is now
 * @param page which one was looked at, or null
 */
public record Visit(UUID id, String type, Instant at, String practiceName, String page) {}
